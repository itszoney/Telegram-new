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
package org.thunderdog.challegram.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.drinkless.tdlib.TdApi;
import org.thunderdog.challegram.R;
import org.thunderdog.challegram.navigation.ViewController;
import org.thunderdog.challegram.telegram.ChatListener;
import org.thunderdog.challegram.telegram.GroupCallListener;
import org.thunderdog.challegram.telegram.Tdlib;
import org.thunderdog.challegram.tool.Screen;
import org.thunderdog.challegram.voip.NTGCallsGroupController;
import org.thunderdog.challegram.widget.AvatarView;
import org.thunderdog.challegram.widget.voip.CallAvatarWavesView;
import org.thunderdog.challegram.widget.voip.CallControlButton;
import org.thunderdog.challegram.widget.voip.CallGradientBackgroundView;

/**
 * Full-screen group call UI. It uses the Telegram 2023 call redesign language:
 * a four-corner animated gradient, avatar waves, a tinted status dot and
 * translucent controls. Spring press states, short color fades and a vertical
 * navigation transition keep the screen fast and fluid.
 */
public class GroupCallController extends ViewController<Void>
    implements NTGCallsGroupController.StateListener, GroupCallListener, ChatListener, View.OnClickListener, Runnable {

  private static final int STATE_CONNECTING = 0;
  private static final int STATE_CONNECTED = 1;
  private static final int STATE_RECONNECTING = 2;
  private static final int STATE_ENDED = 3;
  private static final int STATE_ERROR = 4;

  private static final long IDLE_PAUSE_MS = 10000L;

  private static final int COLOR_WHITE = 0xffffffff;
  private static final int COLOR_TEXT_DIM = 0xccffffff;
  private static final int COLOR_DOT_CONNECTED = 0xff7dffbf;
  private static final int COLOR_DOT_CONNECTING = 0xffffd166;
  private static final int COLOR_DOT_RECONNECTING = 0xffffb266;
  private static final int COLOR_MUTED_CONTENT = 0xff14222e;

  private final long chatId;
  private final int initialGroupCallId;
  private final NTGCallsGroupController call;
  private final Handler handler = new Handler(Looper.getMainLooper());

  private CallGradientBackgroundView backgroundView;
  private CallAvatarWavesView wavesView;
  private AvatarView avatarView;
  private LinearLayout topBar;
  private LinearLayout stage;
  private LinearLayout bottomDock;
  private FrameLayout endedOverlay;
  private LinearLayout endedCard;

  private TextView titleView;
  private TextView subtitleView;
  private TextView statusView;
  private TextView timerView;
  private TextView endedTitleView;
  private TextView endedTextView;
  private View statusDotView;
  private GradientDrawable statusDotDrawable;

  private CallControlButton closeButton;
  private CallControlButton soundButton;
  private CallControlButton muteButton;
  private CallControlButton leaveButton;
  private CallControlButton endedPrimaryButton;

  private Runnable endedAction;

  private ValueAnimatorHolder dotPulse;
  private int state = STATE_CONNECTING;
  private int participantCount = -1;
  private boolean started;
  private boolean listening;
  private boolean finishing;
  private boolean firstShown;
  private boolean destroyed;
  private boolean tickerRunning;
  private boolean idlePaused;
  private long connectedAt;
  private long lastInteraction;

  private final Runnable idleRunnable = new Runnable() {
    @Override
    public void run () {
      if (destroyed || state != STATE_CONNECTED) {
        return;
      }
      if (SystemClock.uptimeMillis() - lastInteraction < IDLE_PAUSE_MS) {
        handler.postDelayed(this, IDLE_PAUSE_MS);
        return;
      }
      idlePaused = true;
      if (backgroundView != null) {
        backgroundView.setCyclingPaused(true);
      }
      if (wavesView != null) {
        wavesView.setPaused(true);
      }
    }
  };

  public GroupCallController (
      @NonNull Context context,
      @NonNull Tdlib tdlib,
      long chatId,
      int groupCallId,
      @NonNull NTGCallsGroupController call
  ) {
    super(context, tdlib);
    this.chatId = chatId;
    this.initialGroupCallId = groupCallId;
    this.call = call;
  }

  @Override
  public int getId () {
    return R.id.controller_voice_chat;
  }

  @Override
  protected boolean usePopupMode () {
    return true;
  }

  @Override
  protected boolean useDropShadow () {
    return false;
  }

  // ── View creation ──────────────────────────────────────────────────────────

  @Override
  protected View onCreateView (Context context) {
    FrameLayout root = new FrameLayout(context) {
      @Override
      public boolean dispatchTouchEvent (MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
          onUserInteraction();
        }
        return super.dispatchTouchEvent(ev);
      }
    };
    root.setBackgroundColor(0xff0a1020);
    root.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    backgroundView = new CallGradientBackgroundView(context);
    root.addView(backgroundView, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ));

    FrameLayout content = new FrameLayout(context);
    root.addView(content, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ));

    buildTopBar(context, content);
    buildStage(context, content);
    buildBottomDock(context, content);
    buildEndedOverlay(context, content);
    root.addView(content);

    setChatTitle();
    backgroundView.setConnecting();
    updateMuteUi(call.isMuted(), false);
    startDotPulse();

    return root;
  }

  private void buildTopBar (Context context, FrameLayout content) {
    topBar = new LinearLayout(context);
    topBar.setOrientation(LinearLayout.HORIZONTAL);
    topBar.setGravity(Gravity.CENTER_VERTICAL);

    closeButton = CallControlButton.circle(context, R.drawable.baseline_close_24, 48f, 0x26ffffff, COLOR_WHITE, 0x38ffffff);
    closeButton.setContentDescription("Leave voice chat");
    closeButton.setOnClickListener(this);
    topBar.addView(closeButton);

    View leftSpace = new View(context);
    topBar.addView(leftSpace, new LinearLayout.LayoutParams(0, 1, 1f));

    TextView label = new TextView(context);
    label.setText("VOICE CHAT");
    label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
    label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    label.setLetterSpacing(0.14f);
    label.setTextColor(0xf0ffffff);
    label.setSingleLine(true);
    label.setGravity(Gravity.CENTER);
    label.setIncludeFontPadding(false);
    label.setPadding(dp(14f), dp(9f), dp(14f), dp(9f));
    label.setBackground(glassDrawable(dp(100f), 0x1fffffff, 0x2effffff));
    topBar.addView(label);

    View rightSpace = new View(context);
    topBar.addView(rightSpace, new LinearLayout.LayoutParams(0, 1, 1f));

    soundButton = CallControlButton.circle(context, R.drawable.baseline_equalizer_24, 48f, 0x26ffffff, COLOR_WHITE, 0x38ffffff);
    soundButton.setContentDescription("Sound settings");
    soundButton.setOnClickListener(this);
    topBar.addView(soundButton);

    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
    );
    lp.leftMargin = dp(18f);
    lp.rightMargin = dp(18f);
    lp.topMargin = Screen.getStatusBarHeight() + dp(12f);
    content.addView(topBar, lp);
  }

  private void buildStage (Context context, FrameLayout content) {
    stage = new LinearLayout(context);
    stage.setOrientation(LinearLayout.VERTICAL);
    stage.setGravity(Gravity.CENTER_HORIZONTAL);
    stage.setPadding(dp(24f), 0, dp(24f), 0);

    FrameLayout avatarStage = new FrameLayout(context);

    wavesView = new CallAvatarWavesView(context);
    avatarStage.addView(wavesView, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ));

    avatarView = new AvatarView(context);
    avatarView.setLettersSizeDp(42f);
    TdApi.Chat chat = tdlib.chat(chatId);
    if (chat != null) {
      avatarView.setChat(tdlib, chat);
    }
    FrameLayout.LayoutParams avatarParams = new FrameLayout.LayoutParams(dp(132f), dp(132f), Gravity.CENTER);
    avatarStage.addView(avatarView, avatarParams);

    View avatarRing = new View(context);
    GradientDrawable ring = new GradientDrawable();
    ring.setShape(GradientDrawable.OVAL);
    ring.setColor(Color.TRANSPARENT);
    ring.setStroke(dp(2f), 0x66ffffff);
    avatarRing.setBackground(ring);
    avatarStage.addView(avatarRing, new FrameLayout.LayoutParams(dp(140f), dp(140f), Gravity.CENTER));

    stage.addView(avatarStage, new LinearLayout.LayoutParams(dp(272f), dp(236f)));

    titleView = new TextView(context);
    titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f);
    titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleView.setTextColor(COLOR_WHITE);
    titleView.setGravity(Gravity.CENTER);
    titleView.setSingleLine(true);
    titleView.setEllipsize(TextUtils.TruncateAt.END);
    titleView.setShadowLayer(dp(8f), 0, dp(2f), 0x59000000);
    stage.addView(titleView, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ));

    subtitleView = new TextView(context);
    subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
    subtitleView.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
    subtitleView.setTextColor(0xc7ffffff);
    subtitleView.setGravity(Gravity.CENTER);
    subtitleView.setSingleLine(true);
    subtitleView.setEllipsize(TextUtils.TruncateAt.END);
    subtitleView.setText("Voice chat");
    LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    );
    subtitleParams.topMargin = dp(9f);
    stage.addView(subtitleView, subtitleParams);

    LinearLayout statusRow = new LinearLayout(context);
    statusRow.setOrientation(LinearLayout.HORIZONTAL);
    statusRow.setGravity(Gravity.CENTER_VERTICAL);

    statusDotView = new View(context);
    statusDotDrawable = new GradientDrawable();
    statusDotDrawable.setShape(GradientDrawable.OVAL);
    statusDotDrawable.setColor(COLOR_DOT_CONNECTING);
    statusDotView.setBackground(statusDotDrawable);
    LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(8f), dp(8f));
    dotParams.rightMargin = dp(8f);
    statusRow.addView(statusDotView, dotParams);

    statusView = new TextView(context);
    statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
    statusView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    statusView.setLetterSpacing(0.10f);
    statusView.setTextColor(COLOR_TEXT_DIM);
    statusView.setSingleLine(true);
    statusView.setText("CONNECTING");
    statusRow.addView(statusView);

    timerView = new TextView(context);
    timerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
    timerView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    timerView.setTextColor(COLOR_WHITE);
    timerView.setSingleLine(true);
    timerView.setGravity(Gravity.CENTER);
    timerView.setText("00:00");
    timerView.setPadding(dp(10f), dp(4f), dp(10f), dp(4f));
    timerView.setBackground(glassDrawable(dp(100f), 0x24ffffff, 0x2effffff));
    timerView.setVisibility(View.GONE);
    LinearLayout.LayoutParams timerParams = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    );
    timerParams.leftMargin = dp(10f);
    statusRow.addView(timerView, timerParams);

    LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    );
    statusParams.topMargin = dp(14f);
    stage.addView(statusRow, statusParams);

    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
    );
    lp.bottomMargin = dp(38f);
    content.addView(stage, lp);
  }

  private void buildBottomDock (Context context, FrameLayout content) {
    bottomDock = new LinearLayout(context);
    bottomDock.setOrientation(LinearLayout.HORIZONTAL);
    bottomDock.setGravity(Gravity.CENTER_VERTICAL);
    bottomDock.setPadding(dp(10f), dp(10f), dp(10f), dp(10f));
    bottomDock.setBackground(glassDrawable(dp(36f), 0x24ffffff, 0x38ffffff));

    muteButton = CallControlButton.pill(
      context,
      R.drawable.baseline_mic_24,
      "Mute",
      126f, 58f, 29f,
      0x24ffffff, 0xf2ffffff,
      COLOR_WHITE, COLOR_MUTED_CONTENT,
      0x38ffffff, 1f
    );
    muteButton.setContentDescription("Mute microphone");
    muteButton.setOnClickListener(this);
    bottomDock.addView(muteButton);

    leaveButton = CallControlButton.pill(
      context,
      R.drawable.baseline_call_end_24,
      "Leave",
      128f, 58f, 29f,
      0xffff4d67, 0xffe23a55,
      COLOR_WHITE, COLOR_WHITE,
      0x3dffffff, 1f
    );
    leaveButton.setContentDescription("Leave voice chat");
    leaveButton.setOnClickListener(this);
    LinearLayout.LayoutParams leaveParams = new LinearLayout.LayoutParams(dp(128f), dp(58f));
    leaveParams.leftMargin = dp(10f);
    bottomDock.addView(leaveButton, leaveParams);

    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
    );
    lp.bottomMargin = Math.max(dp(24f), Screen.getNavigationBarHeight() + dp(12f));
    content.addView(bottomDock, lp);
  }

  private void buildEndedOverlay (Context context, FrameLayout content) {
    endedOverlay = new FrameLayout(context);
    endedOverlay.setBackgroundColor(0xb3060a14);
    endedOverlay.setVisibility(View.GONE);
    endedOverlay.setClickable(true);
    endedOverlay.setOnClickListener(v -> { });

    endedCard = new LinearLayout(context);
    endedCard.setOrientation(LinearLayout.VERTICAL);
    endedCard.setGravity(Gravity.CENTER_HORIZONTAL);
    endedCard.setPadding(dp(26f), dp(28f), dp(26f), dp(26f));
    endedCard.setBackground(glassDrawable(dp(30f), 0xf2131c2b, 0x38ffffff));

    ImageView icon = new ImageView(context);
    icon.setImageResource(R.drawable.baseline_call_end_24);
    icon.setImageTintList(android.content.res.ColorStateList.valueOf(COLOR_WHITE));
    GradientDrawable iconBackground = new GradientDrawable();
    iconBackground.setShape(GradientDrawable.OVAL);
    iconBackground.setColor(0xffff4d67);
    icon.setBackground(iconBackground);
    icon.setPadding(dp(17f), dp(17f), dp(17f), dp(17f));
    endedCard.addView(icon, new LinearLayout.LayoutParams(dp(64f), dp(64f)));

    endedTitleView = new TextView(context);
    endedTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
    endedTitleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    endedTitleView.setTextColor(COLOR_WHITE);
    endedTitleView.setGravity(Gravity.CENTER);
    endedTitleView.setSingleLine(false);
    LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    );
    titleParams.topMargin = dp(18f);
    endedCard.addView(endedTitleView, titleParams);

    endedTextView = new TextView(context);
    endedTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
    endedTextView.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
    endedTextView.setTextColor(0xb8ffffff);
    endedTextView.setGravity(Gravity.CENTER);
    endedTextView.setLineSpacing(dp(3f), 1f);
    LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    );
    textParams.topMargin = dp(8f);
    endedCard.addView(endedTextView, textParams);

    endedPrimaryButton = CallControlButton.pill(
      context,
      R.drawable.baseline_arrow_back_24,
      "Back to chat",
      190f, 54f, 27f,
      0xf2ffffff, 0xffffffff,
      COLOR_MUTED_CONTENT, COLOR_MUTED_CONTENT,
      0x33ffffff, 1f
    );
    endedPrimaryButton.setOnClickListener(this);
    LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(dp(190f), dp(54f));
    buttonParams.topMargin = dp(24f);
    endedCard.addView(endedPrimaryButton, buttonParams);

    FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
    );
    cardParams.leftMargin = dp(28f);
    cardParams.rightMargin = dp(28f);
    endedOverlay.addView(endedCard, cardParams);
    content.addView(endedOverlay, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ));
  }

  private GradientDrawable glassDrawable (float radius, int fill, int stroke) {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setShape(GradientDrawable.RECTANGLE);
    drawable.setCornerRadius(radius);
    drawable.setColor(fill);
    drawable.setStroke(Math.max(1, dp(1f)), stroke);
    return drawable;
  }

  private int dp (float dp) {
    return Screen.dp(dp);
  }

  // ── Lifecycle ──────────────────────────────────────────────────────────────

  @Override
  public void onPrepareToShow () {
    super.onPrepareToShow();
    if (destroyed) {
      return;
    }
    subscribeListeners();
    if (!firstShown) {
      firstShown = true;
      runEntranceAnimation();
      if (!started) {
        started = true;
        call.join(false);
      }
    } else if (state != STATE_ENDED && state != STATE_ERROR) {
      onUserInteraction();
    }
    if (state == STATE_CONNECTED || (state == STATE_RECONNECTING && connectedAt > 0)) {
      startTicker();
    }
    if (state != STATE_ENDED && state != STATE_ERROR) {
      startDotPulse();
    }
  }

  @Override
  public void onCleanAfterHide () {
    super.onCleanAfterHide();
    handler.removeCallbacks(idleRunnable);
    stopTicker();
    stopDotPulse();
    if (backgroundView != null) {
      backgroundView.setCyclingPaused(true);
    }
    if (wavesView != null) {
      wavesView.setPaused(true);
    }
  }

  @Override
  public void onActivityPause () {
    super.onActivityPause();
    handler.removeCallbacks(idleRunnable);
    stopTicker();
    stopDotPulse();
    if (backgroundView != null) {
      backgroundView.setCyclingPaused(true);
    }
    if (wavesView != null) {
      wavesView.setPaused(true);
    }
  }

  @Override
  public void onActivityResume () {
    super.onActivityResume();
    if (destroyed || state == STATE_ENDED || state == STATE_ERROR) {
      return;
    }
    onUserInteraction();
    if (state == STATE_CONNECTED || (state == STATE_RECONNECTING && connectedAt > 0)) {
      startTicker();
    }
    startDotPulse();
  }

  @Override
  public boolean onBackPressed (boolean fromTop) {
    if (state == STATE_ENDED || state == STATE_ERROR) {
      closeEndedScreen();
    } else {
      leaveCall();
    }
    return true;
  }

  @Override
  public void destroy () {
    if (destroyed) {
      return;
    }
    destroyed = true;
    handler.removeCallbacksAndMessages(null);
    stopDotPulse();
    tickerRunning = false;
    call.setStateListener(null);
    call.leave();
    unsubscribeListeners();
    tdlib.ui().finishGroupCallScreen(chatId, this);
    if (avatarView != null) {
      avatarView.performDestroy();
    }
    super.destroy();
  }

  // ── Entry animation and interaction ────────────────────────────────────────

  private void runEntranceAnimation () {
    View root = getWrapUnchecked();
    if (root == null) {
      return;
    }
    root.post(() -> {
      if (destroyed || topBar == null || stage == null || bottomDock == null) {
        return;
      }
      topBar.setAlpha(0f);
      topBar.setTranslationY(-dp(14f));
      stage.setAlpha(0f);
      stage.setScaleX(0.90f);
      stage.setScaleY(0.90f);
      stage.setTranslationY(dp(18f));
      bottomDock.setAlpha(0f);
      bottomDock.setTranslationY(dp(52f));

      topBar.animate().alpha(1f).translationY(0f).setDuration(260L)
        .setInterpolator(new OvershootInterpolator(0.6f)).start();
      stage.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setDuration(430L)
        .setInterpolator(new OvershootInterpolator(0.9f)).setStartDelay(30L).start();
      bottomDock.animate().alpha(1f).translationY(0f).setDuration(390L)
        .setInterpolator(new OvershootInterpolator(0.8f)).setStartDelay(100L).start();
    });
  }

  private void onUserInteraction () {
    lastInteraction = SystemClock.uptimeMillis();
    idlePaused = false;
    if (backgroundView != null) {
      backgroundView.wake();
    }
    if (wavesView != null) {
      wavesView.wake();
    }
    handler.removeCallbacks(idleRunnable);
    if (state == STATE_CONNECTED) {
      handler.postDelayed(idleRunnable, IDLE_PAUSE_MS);
    }
  }

  @Override
  public void onClick (View v) {
    if (finishing || destroyed) {
      return;
    }
    if (v == muteButton) {
      boolean muted = !call.isMuted();
      call.setMuted(muted);
      updateMuteUi(muted, true);
      onUserInteraction();
    } else if (v == soundButton) {
      onUserInteraction();
      CallSoundSettingsController.show(context());
    } else if (v == closeButton || v == leaveButton) {
      leaveCall();
    } else if (v == endedPrimaryButton) {
      if (endedAction != null) {
        endedAction.run();
      }
    }
  }

  private void updateMuteUi (boolean muted, boolean animated) {
    if (muteButton == null) {
      return;
    }
    muteButton.setIcon(muted ? R.drawable.baseline_mic_off_24 : R.drawable.baseline_mic_24);
    muteButton.setLabel(muted ? "Unmute" : "Mute");
    muteButton.setContentDescription(muted ? "Unmute microphone" : "Mute microphone");
    muteButton.setActive(muted, animated);
    if (wavesView != null) {
      wavesView.setMuted(muted);
    }
  }

  private void leaveCall () {
    if (finishing) {
      return;
    }
    finishing = true;
    handler.removeCallbacks(idleRunnable);
    stopTicker();
    stopDotPulse();
    if (backgroundView != null) {
      backgroundView.setCyclingPaused(true);
    }
    if (wavesView != null) {
      wavesView.setPaused(true);
    }
    if (stage != null) {
      stage.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setDuration(160L).start();
    }
    if (bottomDock != null) {
      bottomDock.animate().alpha(0f).translationY(dp(22f)).setDuration(150L).start();
    }
    if (topBar != null) {
      topBar.animate().alpha(0f).setDuration(120L).start();
    }
    handler.postDelayed(() -> {
      if (destroyed) {
        return;
      }
      call.leave();
      navigateBack();
    }, 135L);
  }

  // ── Call state callbacks (may arrive from any thread) ───────────────────────

  private void onMain (Runnable action) {
    handler.post(() -> {
      if (!destroyed) {
        action.run();
      }
    });
  }

  @Override
  public void onConnecting () {
    onMain(this::handleConnecting);
  }

  @Override
  public void onConnected () {
    onMain(this::handleConnected);
  }

  @Override
  public void onReconnecting (int attempt) {
    onMain(() -> handleReconnecting(attempt));
  }

  @Override
  public void onLeft () {
    onMain(() -> {
      if (!finishing && state != STATE_ENDED && state != STATE_ERROR) {
        showEnded("Voice chat ended", "You are no longer in the voice chat.", "Back to chat");
      }
    });
  }

  @Override
  public void onCallEnded () {
    onMain(() -> {
      if (finishing || state == STATE_ENDED || state == STATE_ERROR) {
        return;
      }
      showEnded("Voice chat ended", "The voice chat has ended.", "Back to chat");
    });
  }

  @Override
  public void onError (@NonNull String message) {
    onMain(() -> {
      if (finishing || state == STATE_ENDED || state == STATE_ERROR) {
        return;
      }
      String detail = message != null && !message.isEmpty()
        ? "The voice chat could not be joined.\n" + message
        : "The voice chat could not be joined.";
      showEnded("Could not connect", detail, "Close");
    });
  }

  private void handleConnecting () {
    if (finishing || state == STATE_CONNECTED || state == STATE_RECONNECTING
        || state == STATE_ENDED || state == STATE_ERROR) {
      return;
    }
    state = STATE_CONNECTING;
    setStatus("CONNECTING", COLOR_DOT_CONNECTING, false);
    if (backgroundView != null) {
      backgroundView.setConnecting();
    }
  }

  private void handleConnected () {
    if (finishing || state == STATE_ENDED || state == STATE_ERROR) {
      return;
    }
    boolean wasConnected = state == STATE_CONNECTED;
    state = STATE_CONNECTED;
    if (connectedAt == 0) {
      connectedAt = SystemClock.elapsedRealtime();
    }
    setStatus("CONNECTED", COLOR_DOT_CONNECTED, true);
    if (backgroundView != null) {
      backgroundView.setConnected();
    }
    if (wavesView != null) {
      wavesView.setActive(true);
      wavesView.setMuted(call.isMuted());
    }
    updateMuteUi(call.isMuted(), !wasConnected);
    startTicker();
    startDotPulse();
    onUserInteraction();

    if (!wasConnected && bottomDock != null) {
      bottomDock.animate().cancel();
      bottomDock.animate().scaleX(1.025f).scaleY(1.025f).setDuration(140L).setInterpolator(new OvershootInterpolator(0.6f))
        .withEndAction(() -> {
          if (bottomDock != null && !destroyed) {
            bottomDock.animate().scaleX(1f).scaleY(1f).setDuration(220L)
              .setInterpolator(new OvershootInterpolator(1.1f)).start();
          }
        }).start();
    }
  }

  private void handleReconnecting (int attempt) {
    if (finishing || state == STATE_ENDED || state == STATE_ERROR) {
      return;
    }
    state = STATE_RECONNECTING;
    setStatus("RECONNECTING", COLOR_DOT_RECONNECTING, connectedAt > 0);
    if (backgroundView != null) {
      backgroundView.setReconnecting();
    }
    if (wavesView != null) {
      wavesView.setPaused(true);
    }
    startDotPulse();
    onUserInteraction();
  }

  private void showEnded (String title, String text, String buttonLabel) {
    boolean wasEnded = state == STATE_ENDED || state == STATE_ERROR;
    state = STATE_ENDED;
    handler.removeCallbacks(idleRunnable);
    stopTicker();
    stopDotPulse();
    if (backgroundView != null) {
      backgroundView.setEnded();
    }
    if (wavesView != null) {
      wavesView.setActive(false);
    }
    if (wasEnded) {
      return;
    }
    endedTitleView.setText(title);
    endedTextView.setText(text);
    endedPrimaryButton.setLabel(buttonLabel);
    endedAction = this::closeEndedScreen;
    endedOverlay.setVisibility(View.VISIBLE);
    endedOverlay.setAlpha(0f);
    endedCard.setScaleX(0.88f);
    endedCard.setScaleY(0.88f);
    endedCard.setTranslationY(dp(18f));
    endedOverlay.animate().alpha(1f).setDuration(240L).start();
    endedCard.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(360L)
      .setInterpolator(new OvershootInterpolator(0.9f)).start();
  }

  private void closeEndedScreen () {
    if (finishing || destroyed) {
      return;
    }
    finishing = true;
    navigateBack();
  }

  // ── Status, timer, participants ─────────────────────────────────────────────

  private void setStatus (String label, int dotColor, boolean showTimer) {
    if (statusView != null) {
      statusView.setText(label);
    }
    if (statusDotDrawable != null) {
      statusDotDrawable.setColor(dotColor);
    }
    if (timerView != null) {
      timerView.setVisibility(showTimer ? View.VISIBLE : View.GONE);
    }
    if (statusDotView != null) {
      statusDotView.setAlpha(1f);
    }
  }

  private void startDotPulse () {
    if (statusDotView == null || destroyed || state == STATE_ENDED || state == STATE_ERROR) {
      return;
    }
    if (dotPulse != null && dotPulse.isRunning()) {
      return;
    }
    dotPulse = new ValueAnimatorHolder(statusDotView);
  }

  private void stopDotPulse () {
    if (dotPulse != null) {
      dotPulse.cancel();
      dotPulse = null;
    }
    if (statusDotView != null) {
      statusDotView.setAlpha(1f);
    }
  }

  private void startTicker () {
    if (destroyed) {
      return;
    }
    tickerRunning = true;
    handler.removeCallbacks(this);
    updateTimerText();
    handler.postDelayed(this, 1000L - ((SystemClock.elapsedRealtime() - connectedAt) % 1000L));
  }

  private void stopTicker () {
    tickerRunning = false;
    handler.removeCallbacks(this);
  }

  @Override
  public void run () {
    if (destroyed || !tickerRunning) {
      return;
    }
    if (state == STATE_CONNECTED || (state == STATE_RECONNECTING && connectedAt > 0)) {
      updateTimerText();
      long delay = 1000L - ((SystemClock.elapsedRealtime() - connectedAt) % 1000L);
      handler.postDelayed(this, Math.max(200L, delay));
    } else {
      tickerRunning = false;
    }
  }

  private void updateTimerText () {
    if (timerView == null || connectedAt == 0) {
      return;
    }
    long seconds = Math.max(0L, (SystemClock.elapsedRealtime() - connectedAt) / 1000L);
    long hours = seconds / 3600L;
    long minutes = (seconds % 3600L) / 60L;
    long secs = seconds % 60L;
    String text;
    if (hours > 0) {
      text = String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, secs);
    } else {
      text = String.format(java.util.Locale.US, "%02d:%02d", minutes, secs);
    }
    if (!TextUtils.equals(timerView.getText(), text)) {
      timerView.setText(text);
    }
  }

  private void setChatTitle () {
    String title = null;
    TdApi.Chat chat = tdlib.chat(chatId);
    if (chat != null && !TextUtils.isEmpty(chat.title)) {
      title = chat.title;
    }
    if (titleView != null) {
      titleView.setText(title != null ? title : "Voice chat");
    }
  }

  private void updateParticipantCount (int count) {
    if (count <= 0 || count == participantCount) {
      return;
    }
    participantCount = count;
    if (subtitleView != null) {
      subtitleView.setText(count == 1 ? "1 person in the call" : count + " people in the call");
    }
  }

  // ── TDLib listeners ─────────────────────────────────────────────────────────

  private void subscribeListeners () {
    if (listening) {
      return;
    }
    listening = true;
    tdlib.listeners().subscribeToChatUpdates(chatId, this);
    tdlib.listeners().subscribeForGlobalUpdates(this);
  }

  private void unsubscribeListeners () {
    if (!listening) {
      return;
    }
    listening = false;
    tdlib.listeners().unsubscribeFromChatUpdates(chatId, this);
    tdlib.listeners().unsubscribeFromGlobalUpdates(this);
  }

  @Override
  public void onGroupCallUpdated (TdApi.GroupCall groupCall) {
    final int callId = call.getGroupCallId();
    final int wantedId = callId != 0 ? callId : initialGroupCallId;
    if (groupCall == null || wantedId == 0 || groupCall.id != wantedId) {
      return;
    }
    final int count = groupCall.participantCount;
    onMain(() -> updateParticipantCount(count));
  }

  @Override
  public void onChatTitleChanged (long chatId, String title) {
    if (chatId != this.chatId) {
      return;
    }
    onMain(() -> {
      if (titleView != null) {
        titleView.setText(TextUtils.isEmpty(title) ? "Voice chat" : title);
      }
    });
  }

  // ── Small helpers ──────────────────────────────────────────────────────────

  /** Small wrapper that pulses the status dot alpha without extra animator code in the controller. */
  private static final class ValueAnimatorHolder {
    private final android.animation.ValueAnimator animator;

    ValueAnimatorHolder (View target) {
      animator = android.animation.ValueAnimator.ofFloat(0.35f, 1f);
      animator.setDuration(900L);
      animator.setRepeatCount(android.animation.ValueAnimator.INFINITE);
      animator.setRepeatMode(android.animation.ValueAnimator.REVERSE);
      animator.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
      animator.addUpdateListener(animation -> target.setAlpha((float) animation.getAnimatedValue()));
      animator.start();
    }

    boolean isRunning () {
      return animator.isRunning();
    }

    void cancel () {
      animator.cancel();
      animator.removeAllUpdateListeners();
    }
  }
}
