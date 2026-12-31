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
package org.thunderdog.challegram.widget.voip;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * Organic wave blobs behind the call avatar. Colors and alpha follow the
 * Telegram 2023 call redesign: inner wave white @ 54/255, outer wave white @ 32/255.
 */
public class CallAvatarWavesView extends View {
  private static final int INNER_ALPHA = 0x36;
  private static final int OUTER_ALPHA = 0x20;
  private static final int SEGMENTS = 84;
  private static final float MAX_AVATAR_RADIUS_RATIO = 0.24f;
  private static final float OUTER_RADIUS_RATIO = 1.32f;
  private static final float INNER_RADIUS_RATIO = 1.08f;

  private final Paint outerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint innerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path outerPath = new Path();
  private final Path innerPath = new Path();

  private boolean attached;
  private boolean active;
  private boolean paused;
  private boolean muted;
  private float phase;
  private float intensity;
  private float reveal;
  private long lastFrameTime;
  private boolean frameScheduled;
  private ValueAnimator revealAnimator;

  private final Runnable frameRunnable = new Runnable() {
    @Override
    public void run () {
      frameScheduled = false;
      if (!attached) {
        return;
      }
      long now = SystemClock.uptimeMillis();
      long dt = lastFrameTime == 0 ? 16L : Math.min(40L, now - lastFrameTime);
      lastFrameTime = now;

      float target = paused ? 0f : (muted ? 0.4f : 1f);
      intensity += (target - intensity) * Math.min(1f, dt / 240f);
      if (!paused) {
        phase += dt * 0.001f;
      }
      invalidate();

      boolean keepGoing = attached && active && (!paused || intensity > 0.01f);
      if (keepGoing) {
        scheduleFrame();
      }
    }
  };

  public CallAvatarWavesView (Context context) {
    super(context);
    outerPaint.setColor(0xffffffff);
    innerPaint.setColor(0xffffffff);
    outerPaint.setStyle(Paint.Style.FILL);
    innerPaint.setStyle(Paint.Style.FILL);
    setLayerType(LAYER_TYPE_HARDWARE, null);
  }

  public void setActive (boolean active) {
    if (this.active == active) {
      return;
    }
    this.active = active;
    animateReveal(active ? 1f : 0f, active ? 640L : 240L);
    if (active) {
      paused = false;
      ensureLoop();
    }
  }

  public void setMuted (boolean muted) {
    this.muted = muted;
    ensureLoop();
  }

  public void setPaused (boolean paused) {
    if (this.paused == paused) {
      return;
    }
    this.paused = paused;
    if (!paused && active) {
      ensureLoop();
    }
  }

  public void wake () {
    if (paused) {
      paused = false;
      if (active) {
        ensureLoop();
      }
    }
  }

  private void animateReveal (float to, long duration) {
    if (revealAnimator != null) {
      revealAnimator.cancel();
    }
    revealAnimator = ValueAnimator.ofFloat(reveal, to);
    revealAnimator.setDuration(duration);
    revealAnimator.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
    revealAnimator.addUpdateListener(animation -> {
      reveal = (float) animation.getAnimatedValue();
      invalidate();
    });
    revealAnimator.addListener(new AnimatorListenerAdapter() {
      @Override
      public void onAnimationEnd (Animator animation) {
        if (revealAnimator == animation) {
          revealAnimator = null;
        }
        if (!active && attached && intensity <= 0.01f) {
          invalidate();
        }
      }
    });
    revealAnimator.start();
  }

  private void ensureLoop () {
    if (!attached || frameScheduled || !active) {
      return;
    }
    if (paused && intensity <= 0.01f) {
      return;
    }
    scheduleFrame();
  }

  private void scheduleFrame () {
    frameScheduled = true;
    lastFrameTime = 0L;
    postOnAnimation(frameRunnable);
  }

  @Override
  protected void onDraw (Canvas canvas) {
    if (reveal <= 0.001f) {
      return;
    }
    float cx = getWidth() * 0.5f;
    float cy = getHeight() * 0.5f;
    float avatarRadius = Math.min(getWidth(), getHeight()) * MAX_AVATAR_RADIUS_RATIO;
    float scaledIntensity = Math.max(0f, Math.min(1f, intensity));
    float scale = 0.72f + 0.28f * reveal;
    float t = phase;

    outerPaint.setAlpha(Math.round(OUTER_ALPHA * reveal));
    innerPaint.setAlpha(Math.round(INNER_ALPHA * reveal));

    // Outer wave
    buildWavePath(outerPath, cx, cy, avatarRadius * OUTER_RADIUS_RATIO * scale, t, 0.070f + 0.035f * scaledIntensity, 1.3f);
    canvas.drawPath(outerPath, outerPaint);

    // Inner wave
    buildWavePath(innerPath, cx, cy, avatarRadius * INNER_RADIUS_RATIO * scale, t * 1.15f, 0.050f + 0.025f * scaledIntensity, 2.4f);
    canvas.drawPath(innerPath, innerPaint);
  }

  private void buildWavePath (Path path, float cx, float cy, float radius, float time, float wobble, float offset) {
    path.reset();
    for (int i = 0; i <= SEGMENTS; i++) {
      float angle = (float) (Math.PI * 2.0 * i / SEGMENTS);
      float shape =
        0.55f * (float) Math.sin(3f * angle + time * 1.05f + offset) +
        0.30f * (float) Math.sin(5f * angle - time * 0.72f + offset * 1.7f) +
        0.15f * (float) Math.sin(2f * angle + time * 0.46f + offset * 0.6f);
      float breathe = 1f + 0.035f * (float) Math.sin(time * 1.4f + offset);
      float r = radius * breathe * (1f + wobble * shape);
      float x = cx + r * (float) Math.cos(angle);
      float y = cy + r * (float) Math.sin(angle);
      if (i == 0) {
        path.moveTo(x, y);
      } else {
        path.lineTo(x, y);
      }
    }
    path.close();
  }

  @Override
  protected void onAttachedToWindow () {
    super.onAttachedToWindow();
    attached = true;
    if (active) {
      ensureLoop();
    }
  }

  @Override
  protected void onDetachedFromWindow () {
    super.onDetachedFromWindow();
    attached = false;
    removeCallbacks(frameRunnable);
    frameScheduled = false;
    if (revealAnimator != null) {
      revealAnimator.cancel();
      revealAnimator = null;
    }
  }
}
