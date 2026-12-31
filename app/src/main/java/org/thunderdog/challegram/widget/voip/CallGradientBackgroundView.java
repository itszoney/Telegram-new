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
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * Four-corner call gradient based on the Telegram 2023 call redesign.
 * Palettes crossfade and cycle while the call is active.
 */
public class CallGradientBackgroundView extends View {
  // Blue-Violet
  private static final int[] BLUE_VIOLET = { 0xff20a4d7, 0xff3f8bea, 0xff8148ec, 0xffb456d8 };
  // Blue-Green
  private static final int[] BLUE_GREEN = { 0xff08b0a3, 0xff17aae4, 0xff3b7af1, 0xff4576e9 };
  // Green
  private static final int[] GREEN = { 0xffa9cc66, 0xff5ab147, 0xff07ba63, 0xff07a9ac };
  // Orange-Red, used for weak signal or reconnect
  private static final int[] WARM = { 0xffdb904c, 0xffde7238, 0xffe7618f, 0xffe86958 };

  private static final int[] CONNECTED_ORDER = { 0, 1, 2 }; // Green -> Blue-Violet -> Blue-Green
  private static final long CONNECTING_CYCLE_MS = 3200L;
  private static final long CONNECTED_CYCLE_MS = 6500L;
  private static final long COLOR_FADE_MS = 1100L;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private final int[] displayed = new int[4];
  private final int[] from = new int[4];
  private final int[] target = new int[4];

  private final Bitmap gradientBitmap;
  private final int[] pixels = new int[32 * 32];
  private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
  private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Rect drawRect = new Rect();

  private ValueAnimator colorAnimator;
  private boolean attached;
  private boolean connected;
  private boolean weak;
  private boolean paused;
  private int cycleIndex;

  private final Runnable cycleRunnable = new Runnable() {
    @Override
    public void run () {
      if (!attached || paused || weak) {
        return;
      }
      int[] next;
      long delay;
      if (connected) {
        cycleIndex = (cycleIndex + 1) % CONNECTED_ORDER.length;
        next = paletteForConnectedIndex(cycleIndex);
        delay = CONNECTED_CYCLE_MS;
      } else {
        cycleIndex ^= 1;
        next = cycleIndex == 0 ? BLUE_VIOLET : BLUE_GREEN;
        delay = CONNECTING_CYCLE_MS;
      }
      applyPalette(next, true);
      handler.postDelayed(this, delay);
    }
  };

  public CallGradientBackgroundView (Context context) {
    super(context);
    gradientBitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
    System.arraycopy(BLUE_VIOLET, 0, displayed, 0, 4);
    rebuildBitmap();
  }

  private static int[] paletteForConnectedIndex (int index) {
    switch (index) {
      case 1:
        return BLUE_VIOLET;
      case 2:
        return BLUE_GREEN;
      case 0:
      default:
        return GREEN;
    }
  }

  /** Initial connecting state: Blue-Violet and Blue-Green alternate. */
  public void setConnecting () {
    connected = false;
    weak = false;
    cycleIndex = 0;
    handler.removeCallbacks(cycleRunnable);
    applyPalette(BLUE_VIOLET, true);
    scheduleNext(CONNECTING_CYCLE_MS);
  }

  /** Connected state: Green first, then all three main palettes cycle. */
  public void setConnected () {
    connected = true;
    weak = false;
    cycleIndex = 0;
    handler.removeCallbacks(cycleRunnable);
    applyPalette(GREEN, true);
    scheduleNext(CONNECTED_CYCLE_MS);
  }

  /** Reconnect or weak-network state: warm palette, no cycling. */
  public void setReconnecting () {
    weak = true;
    handler.removeCallbacks(cycleRunnable);
    applyPalette(WARM, true);
  }

  /** Stop on a calm main palette after the call ends. */
  public void setEnded () {
    weak = false;
    connected = false;
    paused = true;
    handler.removeCallbacks(cycleRunnable);
    applyPalette(BLUE_VIOLET, true);
  }

  /** Pause or resume palette cycling without changing the current colors. */
  public void setCyclingPaused (boolean paused) {
    if (this.paused == paused) {
      return;
    }
    this.paused = paused;
    handler.removeCallbacks(cycleRunnable);
    if (!paused && attached && !weak) {
      scheduleNext(1200L);
    }
  }

  public void wake () {
    setCyclingPaused(false);
  }

  private void scheduleNext (long delay) {
    handler.removeCallbacks(cycleRunnable);
    if (attached && !paused && !weak) {
      handler.postDelayed(cycleRunnable, delay);
    }
  }

  private void applyPalette (int[] colors, boolean animated) {
    if (colors == null) {
      return;
    }
    if (colorAnimator != null) {
      colorAnimator.cancel();
      colorAnimator = null;
    }
    System.arraycopy(displayed, 0, from, 0, 4);
    System.arraycopy(colors, 0, target, 0, 4);
    if (!animated) {
      System.arraycopy(target, 0, displayed, 0, 4);
      rebuildBitmap();
      invalidate();
      return;
    }
    ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
    animator.setDuration(COLOR_FADE_MS);
    animator.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
    animator.addUpdateListener(animation -> {
      float fraction = (float) animation.getAnimatedValue();
      for (int i = 0; i < 4; i++) {
        displayed[i] = blendColor(from[i], target[i], fraction);
      }
      rebuildBitmap();
      postInvalidateOnAnimation();
    });
    animator.addListener(new AnimatorListenerAdapter() {
      @Override
      public void onAnimationEnd (Animator animation) {
        if (colorAnimator == animation) {
          colorAnimator = null;
        }
      }
    });
    colorAnimator = animator;
    animator.start();
  }

  private void rebuildBitmap () {
    final int size = 32;
    int i = 0;
    for (int y = 0; y < size; y++) {
      float fy = y / (float) (size - 1);
      int left = blendColor(displayed[0], displayed[2], fy);
      int right = blendColor(displayed[1], displayed[3], fy);
      for (int x = 0; x < size; x++) {
        float fx = x / (float) (size - 1);
        pixels[i++] = blendColor(left, right, fx);
      }
    }
    gradientBitmap.setPixels(pixels, 0, size, 0, 0, size, size);
  }

  private static int blendColor (int from, int to, float fraction) {
    float t = Math.max(0f, Math.min(1f, fraction));
    int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t);
    int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
    int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
    int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
    return Color.argb(a, r, g, b);
  }

  @Override
  protected void onSizeChanged (int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    drawRect.set(0, 0, w, h);
    // A soft top-left highlight gives the gradient a modern, glassy light source.
    glowPaint.setShader(new RadialGradient(
      w * 0.12f, h * 0.08f, Math.max(w, h) * 0.72f,
      0x30ffffff, 0x00ffffff, Shader.TileMode.CLAMP
    ));
  }

  @Override
  protected void onDraw (Canvas canvas) {
    if (drawRect.right != getWidth() || drawRect.bottom != getHeight()) {
      drawRect.set(0, 0, getWidth(), getHeight());
    }
    canvas.drawBitmap(gradientBitmap, null, drawRect, bitmapPaint);
    canvas.drawRect(drawRect, glowPaint);
  }

  @Override
  protected void onAttachedToWindow () {
    super.onAttachedToWindow();
    attached = true;
    if (!weak) {
      scheduleNext(connected ? CONNECTED_CYCLE_MS : CONNECTING_CYCLE_MS);
    }
  }

  @Override
  protected void onDetachedFromWindow () {
    super.onDetachedFromWindow();
    attached = false;
    handler.removeCallbacks(cycleRunnable);
    if (colorAnimator != null) {
      colorAnimator.cancel();
      colorAnimator = null;
    }
  }
}
