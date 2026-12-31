/*
 * This file is a part of Telegram X
 * Copyright © 2014 (tgx-android@pm.me)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package org.thunderdog.challegram.voip;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.drinkless.tdlib.TdApi;
import org.json.JSONObject;
import org.thunderdog.challegram.Log;
import org.thunderdog.challegram.telegram.GroupCallListener;
import org.thunderdog.challegram.telegram.Tdlib;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import io.github.pytgcalls.ConnectionChangeCallback;
import io.github.pytgcalls.ConnectionInfo;
import io.github.pytgcalls.ConnectionState;
import io.github.pytgcalls.NTgCalls;
import io.github.pytgcalls.media.AudioDescription;
import io.github.pytgcalls.media.DeviceInfo;
import io.github.pytgcalls.media.MediaDescription;
import io.github.pytgcalls.media.MediaDevices;
import io.github.pytgcalls.media.MediaSource;
import io.github.pytgcalls.media.StreamMode;

/**
 * Group call media controller built on NTgCalls (https://github.com/pytgcalls/ntgcalls).
 *
 * NTgCalls creates the join payload and carries the media. TDLib does the signaling:
 *   - {@code JoinVideoChat} for voice/video chats and live streams bound to a chat.
 *   - {@code JoinGroupCall} for group calls not bound to a chat (invite links only).
 *
 * Handles mute/unmute, leave, reconnect on connection loss and remote call end.
 */
public class NTGCallsGroupController {

  private static final String TAG = "NTGCallsGroupController";

  private static final int SAMPLE_RATE = 48000;
  private static final int CHANNEL_COUNT = 2;
  private static final int MAX_RECONNECT_ATTEMPTS = 3;
  private static final long RECONNECT_DELAY_MS = 2000L;

  /** NTgCalls needs an arbitrary unique id for calls that are not bound to a chat. */
  private static final AtomicLong NEXT_CALL_KEY = new AtomicLong(-0x2000000000000000L);

  public interface StateListener {
    void onConnecting ();
    void onConnected ();
    void onReconnecting (int attempt);
    void onLeft ();
    void onCallEnded ();
    void onError (@NonNull String message);
  }

  private final Tdlib tdlib;
  private volatile @Nullable StateListener stateListener;
  private final Handler handler = new Handler(Looper.getMainLooper());

  // Chat-bound video chat (JoinVideoChat)
  private final boolean chatBound;
  private final long chatId;
  private final int videoChatId;
  private final @Nullable String inviteHash;

  // Call not bound to a chat (JoinGroupCall with InputGroupCallLink)
  private final @Nullable String inviteLink;

  /** Key passed to NTgCalls as chat id. */
  private long callKey;

  private @Nullable NTgCalls ntgCalls;
  private volatile boolean joined;
  private volatile boolean leaving;
  private volatile boolean listening;
  private volatile int groupCallId;
  private volatile int reconnectAttempts;
  private volatile boolean reconnectScheduled;
  private volatile boolean muted;
  private volatile boolean tdlibJoined;

  private final GroupCallListener groupCallListener = new GroupCallListener() {
    @Override
    public void onGroupCallUpdated (TdApi.GroupCall groupCall) {
      int id = groupCallId;
      if (id != 0 && groupCall.id == id && !groupCall.isActive && ntgCalls != null && !leaving) {
        handleCallEnded();
      }
    }
  };

  /** Controller for a voice chat, video chat or live stream bound to a chat. */
  public NTGCallsGroupController (
      @NonNull Tdlib tdlib,
      long chatId,
      int videoChatId,
      @Nullable StateListener stateListener
  ) {
    this.tdlib = tdlib;
    this.stateListener = stateListener;
    this.chatBound = true;
    this.chatId = chatId;
    this.callKey = chatId;
    this.videoChatId = videoChatId;
    this.inviteHash = null;
    this.inviteLink = null;
    this.groupCallId = videoChatId;
  }

  /** Controller for a group call not bound to a chat, joined by its invite link. */
  public NTGCallsGroupController (
      @NonNull Tdlib tdlib,
      @NonNull String inviteLink,
      @Nullable StateListener stateListener
  ) {
    this.tdlib = tdlib;
    this.stateListener = stateListener;
    this.chatBound = false;
    this.chatId = 0;
    this.callKey = NEXT_CALL_KEY.getAndDecrement();
    this.videoChatId = 0;
    this.inviteHash = null;
    this.inviteLink = inviteLink;
    this.groupCallId = 0;
  }

  // ── Join / leave ───────────────────────────────────────────────────────────

  /** Create the NTgCalls call, join through TDLib and connect NTgCalls. */
  public void join (boolean muted) {
    synchronized (this) {
      if (ntgCalls != null) {
        return;
      }
      this.muted = muted;
      this.leaving = false;
      this.reconnectAttempts = 0;
      this.reconnectScheduled = false;
    }
    startJoin();
  }

  /** Leave the group call and release resources. */
  public void leave () {
    NTgCalls client;
    synchronized (this) {
      if (leaving) return;
      leaving = true;
      client = ntgCalls;
      ntgCalls = null;
      joined = false;
    }
    handler.removeCallbacksAndMessages(null);
    stopClient(client);
    leaveTdlib();
    unsubscribeGroupCallUpdates();
    if (stateListener != null) {
      stateListener.onLeft();
    }
  }

  public boolean isJoined () {
    return joined;
  }

  public int getGroupCallId () {
    return groupCallId;
  }

  /** Replace the listener that receives call state changes. May be called from any thread. */
  public void setStateListener (@Nullable StateListener stateListener) {
    this.stateListener = stateListener;
  }

  public boolean isMuted () {
    return muted;
  }

  // ── Mute ───────────────────────────────────────────────────────────────────

  /** Mute or unmute the local microphone. */
  public void setMuted (boolean muted) {
    this.muted = muted;
    NTgCalls client;
    boolean isJoined;
    int callId;
    synchronized (this) {
      client = ntgCalls;
      isJoined = joined;
      callId = groupCallId;
    }
    if (client != null && isJoined) {
      try {
        if (muted) {
          client.mute(callKey);
        } else {
          client.unmute(callKey);
        }
      } catch (Throwable t) {
        Log.e(TAG, "NTgCalls setMuted failed", t);
      }
    }
    if (callId != 0) {
      tdlib.send(
        new TdApi.ToggleGroupCallParticipantIsMuted(callId, new TdApi.MessageSenderUser(tdlib.myUserId()), muted),
        (ok, error) -> {
          if (error != null) {
            Log.w(TAG, "ToggleGroupCallParticipantIsMuted failed: " + error.message);
          }
        }
      );
    }
  }

  // ── Join internals ─────────────────────────────────────────────────────────

  private void startJoin () {
    final long key = callKey;
    final NTgCalls client;
    try {
      client = createClient(key);
    } catch (Throwable t) {
      Log.e(TAG, "NTgCalls init failed", t);
      notifyError(messageOf(t));
      return;
    }

    final String payload;
    final int audioSsrc;
    try {
      payload = client.createCall(key);
      audioSsrc = parseSsrc(payload);
      client.setStreamSources(key, StreamMode.CAPTURE, buildCaptureDescription());
      client.setStreamSources(key, StreamMode.PLAYBACK, buildPlaybackDescription());
    } catch (Throwable t) {
      Log.e(TAG, "NTgCalls createCall failed", t);
      stopClient(client);
      notifyError(messageOf(t));
      return;
    }

    synchronized (this) {
      if (leaving) {
        stopClient(client);
        return;
      }
      ntgCalls = client;
    }

    subscribeGroupCallUpdates();
    requestTdlibJoin(client, audioSsrc, payload, false);
  }

  /** Send the NTgCalls payload to TDLib and return the join payload through onJoinPayload. */
  private void requestTdlibJoin (NTgCalls client, int audioSsrc, String payload, boolean isRejoin) {
    TdApi.GroupCallJoinParameters joinParameters =
      new TdApi.GroupCallJoinParameters(audioSsrc, payload, muted, false);

    if (chatBound) {
      String hash = inviteHash != null ? inviteHash : "";
      tdlib.send(
        new TdApi.JoinVideoChat(videoChatId, null, joinParameters, hash),
        (joinText, error) -> {
          if (error != null) {
            onTdlibJoinFailed(client, isRejoin, error.message != null ? error.message : "JoinVideoChat failed");
            return;
          }
          handleJoinPayload(client, joinText != null ? joinText.text : null, isRejoin);
        }
      );
    } else {
      tdlib.send(
        new TdApi.JoinGroupCall(new TdApi.InputGroupCallLink(inviteLink), joinParameters),
        (info, error) -> {
          if (error != null) {
            onTdlibJoinFailed(client, isRejoin, error.message != null ? error.message : "JoinGroupCall failed");
            return;
          }
          groupCallId = info.groupCallId;
          handleJoinPayload(client, info.joinPayload, isRejoin);
        }
      );
    }
  }

  private void onTdlibJoinFailed (NTgCalls client, boolean isRejoin, String message) {
    if (isRejoin) {
      scheduleReconnect(message);
    } else {
      onJoinFailed(client, message);
    }
  }

  private NTgCalls createClient (final long key) {
    final NTgCalls client = new NTgCalls();
    client.onConnectionChange(new ConnectionChangeCallback() {
      @Override
      public void onConnectionChange (long id, ConnectionInfo info) {
        if (id == key) {
          handleConnectionState(client, info.state);
        }
      }
    });
    return client;
  }

  private void handleJoinPayload (NTgCalls client, @Nullable String joinPayload, boolean isRejoin) {
    synchronized (this) {
      if (leaving || ntgCalls != client) {
        return;
      }
    }
    if (joinPayload == null || joinPayload.isEmpty()) {
      if (isRejoin) {
        scheduleReconnect("Join payload is empty");
      } else {
        onJoinFailed(client, "Join payload is empty");
      }
      return;
    }
    tdlibJoined = true;
    try {
      client.connect(callKey, joinPayload, false);
      synchronized (this) {
        if (ntgCalls == client) {
          joined = true;
          reconnectAttempts = 0;
        }
      }
    } catch (Throwable t) {
      Log.e(TAG, "NTgCalls connect failed", t);
      if (isRejoin) {
        scheduleReconnect(messageOf(t));
      } else {
        onJoinFailed(client, messageOf(t));
      }
    }
  }

  private void onJoinFailed (NTgCalls client, String message) {
    synchronized (this) {
      if (ntgCalls == client) {
        ntgCalls = null;
      }
      joined = false;
    }
    stopClient(client);
    if (leaving) return;
    // A TDLib join error will not fix itself by retrying: report it.
    leaveTdlib();
    unsubscribeGroupCallUpdates();
    notifyError(message);
  }

  // ── Connection state and reconnect ─────────────────────────────────────────

  private void handleConnectionState (NTgCalls client, ConnectionState state) {
    synchronized (this) {
      if (leaving || ntgCalls != client) {
        return;
      }
    }
    switch (state) {
      case CONNECTED:
        synchronized (this) {
          reconnectAttempts = 0;
          reconnectScheduled = false;
        }
        if (stateListener != null) {
          stateListener.onConnected();
        }
        break;
      case FAILED:
      case TIMEOUT:
        scheduleReconnect("NTgCalls connection " + state.name().toLowerCase());
        break;
      case CLOSED:
        handleCallEnded();
        break;
      case CONNECTING:
        if (stateListener != null) {
          stateListener.onConnecting();
        }
        break;
      default:
        break;
    }
  }

  private void scheduleReconnect (String reason) {
    int attempt;
    synchronized (this) {
      if (leaving || reconnectScheduled) return;
      attempt = ++reconnectAttempts;
      if (attempt <= MAX_RECONNECT_ATTEMPTS) {
        reconnectScheduled = true;
      }
    }
    if (attempt > MAX_RECONNECT_ATTEMPTS) {
      NTgCalls client;
      synchronized (this) {
        client = ntgCalls;
        ntgCalls = null;
        joined = false;
      }
      stopClient(client);
      leaveTdlib();
      unsubscribeGroupCallUpdates();
      notifyError(reason);
      return;
    }
    if (stateListener != null) {
      stateListener.onReconnecting(attempt);
    }
    handler.postDelayed(this::reconnect, RECONNECT_DELAY_MS);
  }

  private void reconnect () {
    NTgCalls client;
    synchronized (this) {
      reconnectScheduled = false;
      if (leaving) return;
      client = ntgCalls;
    }
    if (client == null) return;

    // NTgCalls 4.x can recreate the connection in place. It returns a new join
    // payload with a new audio SSRC, which TDLib must send to the call again.
    final String payload;
    final int audioSsrc;
    try {
      payload = client.rejoin(callKey);
      audioSsrc = parseSsrc(payload);
    } catch (Throwable t) {
      Log.e(TAG, "NTgCalls rejoin failed", t);
      scheduleReconnect(messageOf(t));
      return;
    }
    requestTdlibJoin(client, audioSsrc, payload, true);
  }

  private void handleCallEnded () {
    NTgCalls client;
    synchronized (this) {
      if (leaving) return;
      leaving = true;
      client = ntgCalls;
      ntgCalls = null;
      joined = false;
      groupCallId = 0;
    }
    handler.removeCallbacksAndMessages(null);
    stopClient(client);
    unsubscribeGroupCallUpdates();
    if (stateListener != null) {
      stateListener.onCallEnded();
    }
  }

  // ── Helpers ────────────────────────────────────────────────────────────────

  private void stopClient (@Nullable NTgCalls client) {
    if (client == null) return;
    try {
      client.stop(callKey);
    } catch (Throwable t) {
      Log.e(TAG, "NTgCalls stop failed", t);
    }
  }

  private void leaveTdlib () {
    if (!tdlibJoined) return;
    tdlibJoined = false;
    int callId = groupCallId;
    if (!chatBound) {
      groupCallId = 0;
    }
    if (callId != 0) {
      tdlib.send(new TdApi.LeaveGroupCall(callId), (ok, error) -> {
        if (error != null) {
          Log.w(TAG, "LeaveGroupCall failed: " + error.message);
        }
      });
    }
  }

  private void subscribeGroupCallUpdates () {
    synchronized (this) {
      if (listening) return;
      listening = true;
    }
    tdlib.listeners().subscribeForGlobalUpdates(groupCallListener);
  }

  private void unsubscribeGroupCallUpdates () {
    synchronized (this) {
      if (!listening) return;
      listening = false;
    }
    tdlib.listeners().unsubscribeFromGlobalUpdates(groupCallListener);
  }

  private MediaDescription buildCaptureDescription () {
    return new MediaDescription(
      new AudioDescription(MediaSource.DEVICE, SAMPLE_RATE, CHANNEL_COUNT, defaultDevice(true), false),
      null,
      null,
      null
    );
  }

  private MediaDescription buildPlaybackDescription () {
    return new MediaDescription(
      null,
      new AudioDescription(MediaSource.DEVICE, SAMPLE_RATE, CHANNEL_COUNT, defaultDevice(false), false),
      null,
      null
    );
  }

  /** @return the first device metadata, or an empty string for the system default. */
  private static @NonNull String defaultDevice (boolean microphone) {
    try {
      MediaDevices devices = NTgCalls.getMediaDevices();
      List<DeviceInfo> list = microphone ? devices.microphone : devices.speaker;
      if (list != null && !list.isEmpty() && list.get(0).metadata != null) {
        return list.get(0).metadata;
      }
    } catch (Throwable t) {
      Log.e(TAG, "NTgCalls getMediaDevices failed", t);
    }
    return "";
  }

  /** The NTgCalls join payload carries the outgoing audio SSRC in the "ssrc" field. */
  private static int parseSsrc (String payload) {
    try {
      return new JSONObject(payload).optInt("ssrc", 0);
    } catch (Throwable t) {
      Log.e(TAG, "Cannot read ssrc from NTgCalls payload", t);
      return 0;
    }
  }

  private static String messageOf (Throwable t) {
    return t.getMessage() != null ? t.getMessage() : "unknown";
  }

  private void notifyError (String message) {
    if (stateListener != null) {
      stateListener.onError(message);
    }
  }
}
