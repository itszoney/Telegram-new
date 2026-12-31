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
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Pill or circle button for the call screen. It has a spring press animation
 * and a short color crossfade between inactive and active states.
 */
public class CallControlButton extends LinearLayout {
  private final ImageView iconView;
  private final TextView labelView;
  private final GradientDrawable backgroundDrawable = new GradientDrawable();

  private float cornerRadius;
  private float strokeWidth;
  private int strokeColor;
  private int normalBackground;
  private int activeBackground;
  private int normalContent;
  private int activeContent;
  private boolean active;
  private float colorProgress;
  private ValueAnimator colorAnimator;

  public CallControlButton (@NonNull Context context) {
    super(context);
    setOrientation(HORIZONTAL);
    setGravity(Gravity.CENTER);
    setClickable(true);
    setFocusable(true);
    setBackground(backgroundDrawable);

    iconView = new ImageView(context);
    iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    iconView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    addView(iconView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

    labelView = new TextView(context);
    labelView.setSingleLine(true);
    labelView.setIncludeFontPadding(false);
    labelView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
    labelView.setLetterSpacing(0.01f);
    labelView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    addView(labelView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
  }

  private int dp (float dp) {
    return Math.round(dp * getResources().getDisplayMetrics().density);
  }

  /** Create a pill button and set its layout size and rounded shape. */
  public static CallControlButton pill (
      @NonNull Context context,
      @DrawableRes int icon,
      @Nullable CharSequence label,
      float widthDp,
      float heightDp,
      float radiusDp,
      int normalBackground,
      int activeBackground,
      int normalContent,
      int activeContent,
      int strokeColor,
      float strokeDp
  ) {
    CallControlButton button = new CallControlButton(context);
    button.setLayoutParams(new LinearLayout.LayoutParams(button.dp(widthDp), button.dp(heightDp)));
    button.setIconLabel(icon, label, 22f, 15f);
    button.configureShape(radiusDp, normalBackground, activeBackground, normalContent, activeContent, strokeColor, strokeDp);
    return button;
  }

  /** Create a circular icon-only button. */
  public static CallControlButton circle (
      @NonNull Context context,
      @DrawableRes int icon,
      float sizeDp,
      int background,
      int content,
      int strokeColor
  ) {
    CallControlButton button = new CallControlButton(context);
    button.setLayoutParams(new LinearLayout.LayoutParams(button.dp(sizeDp), button.dp(sizeDp)));
    button.setOrientation(VERTICAL);
    button.setIconLabel(icon, null, 22f, 15f);
    button.configureShape(sizeDp / 2f, background, background, content, content, strokeColor, 1f);
    return button;
  }

  public void setIconLabel (@DrawableRes int icon, @Nullable CharSequence label, float iconDp, float textDp) {
    int iconSize = dp(iconDp);
    LayoutParams iconParams = (LayoutParams) iconView.getLayoutParams();
    iconParams.width = iconSize;
    iconParams.height = iconSize;
    iconParams.setMargins(0, 0, 0, 0);
    iconView.setImageResource(icon);
    iconView.setLayoutParams(iconParams);

    labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, textDp);
    if (label != null && label.length() > 0) {
      LayoutParams labelParams = (LayoutParams) labelView.getLayoutParams();
      labelParams.setMargins(dp(8f), 0, 0, 0);
      labelView.setLayoutParams(labelParams);
      labelView.setText(label);
      labelView.setVisibility(VISIBLE);
    } else {
      labelView.setVisibility(GONE);
    }
  }

  public void setIcon (@DrawableRes int icon) {
    iconView.setImageResource(icon);
  }

  public void setLabel (@Nullable CharSequence label) {
    if (label == null || label.length() == 0) {
      labelView.setVisibility(GONE);
    } else {
      labelView.setText(label);
      labelView.setVisibility(VISIBLE);
    }
  }

  public void configureShape (
      float radiusDp,
      int normalBackground,
      int activeBackground,
      int normalContent,
      int activeContent,
      int strokeColor,
      float strokeDp
  ) {
    this.cornerRadius = dp(radiusDp);
    this.strokeWidth = dp(strokeDp);
    this.strokeColor = strokeColor;
    this.normalBackground = normalBackground;
    this.activeBackground = activeBackground;
    this.normalContent = normalContent;
    this.activeContent = activeContent;
    backgroundDrawable.setShape(GradientDrawable.RECTANGLE);
    backgroundDrawable.setCornerRadius(cornerRadius);
    if (strokeWidth > 0f) {
      backgroundDrawable.setStroke(Math.max(1, Math.round(strokeWidth)), strokeColor);
    }
    applyColorProgress(colorProgress);
  }

  public void setActive (boolean active, boolean animated) {
    if (this.active == active) {
      return;
    }
    this.active = active;
    if (colorAnimator != null) {
      colorAnimator.cancel();
      colorAnimator = null;
    }
    final float to = active ? 1f : 0f;
    if (!animated) {
      applyColorProgress(to);
      return;
    }
    ValueAnimator animator = ValueAnimator.ofFloat(colorProgress, to);
    animator.setDuration(190L);
    animator.addUpdateListener(animation -> applyColorProgress((float) animation.getAnimatedValue()));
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

  private void applyColorProgress (float progress) {
    colorProgress = progress;
    int background = blendColor(normalBackground, activeBackground, progress);
    int content = blendColor(normalContent, activeContent, progress);
    backgroundDrawable.setColor(background);
    if (strokeWidth > 0f) {
      backgroundDrawable.setStroke(Math.max(1, Math.round(strokeWidth)), strokeColor);
    }
    iconView.setImageTintList(ColorStateList.valueOf(content));
    labelView.setTextColor(content);
    invalidate();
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
  public boolean onTouchEvent (MotionEvent event) {
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        if (isEnabled()) {
          animate().cancel();
          animate().scaleX(0.94f).scaleY(0.94f).setDuration(90L).start();
          performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        break;
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        animate().cancel();
        animate()
          .scaleX(1f).scaleY(1f)
          .setDuration(220L)
          .setInterpolator(new OvershootInterpolator(1.4f))
          .start();
        break;
      default:
        break;
    }
    return super.onTouchEvent(event);
  }
}
