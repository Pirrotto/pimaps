package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;
import app.organicmaps.util.ThemeUtils;

/**
 * PiMaps: draws each settings group (the rows between two category titles) as one rounded card,
 * like modern Android settings. Purely visual: it does not change the preferences themselves.
 */
final class PiMapsPreferenceCards extends RecyclerView.ItemDecoration
{
  private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path mPath = new Path();
  private final RectF mRect = new RectF();
  private final float mRadius;
  private final int mSide;
  private final int mGap;

  PiMapsPreferenceCards(@NonNull Context context)
  {
    final float d = context.getResources().getDisplayMetrics().density;
    mRadius = 20 * d;
    mSide = Math.round(16 * d);
    mGap = Math.round(6 * d);
    final int attr = ThemeUtils.isNightTheme() ? com.google.android.material.R.attr.colorSurfaceContainerHigh
                                               : com.google.android.material.R.attr.colorSurfaceContainerLowest;
    mPaint.setColor(ThemeUtils.getColor(context, attr));
  }

  private static boolean isCard(@NonNull RecyclerView parent, int position)
  {
    if (position == RecyclerView.NO_POSITION || !(parent.getAdapter() instanceof PreferenceGroupAdapter))
      return false;
    final PreferenceGroupAdapter adapter = (PreferenceGroupAdapter) parent.getAdapter();
    if (position < 0 || position >= adapter.getItemCount())
      return false;
    final Preference pref = adapter.getItem(position);
    return pref != null && !(pref instanceof PreferenceCategory);
  }

  @Override
  public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent,
                             @NonNull RecyclerView.State state)
  {
    final int pos = parent.getChildAdapterPosition(view);
    outRect.left = mSide;
    outRect.right = mSide;
    if (isCard(parent, pos) && !isCard(parent, pos + 1))
      outRect.bottom = mGap;
  }

  @Override
  public void onDraw(@NonNull Canvas c, @NonNull RecyclerView parent, @NonNull RecyclerView.State state)
  {
    final int count = parent.getChildCount();
    int i = 0;
    while (i < count)
    {
      final View first = parent.getChildAt(i);
      final int firstPos = parent.getChildAdapterPosition(first);
      if (!isCard(parent, firstPos))
      {
        i++;
        continue;
      }
      int j = i;
      while (j + 1 < count && isCard(parent, parent.getChildAdapterPosition(parent.getChildAt(j + 1))))
        j++;
      final View last = parent.getChildAt(j);
      final int lastPos = parent.getChildAdapterPosition(last);

      final boolean roundTop = !isCard(parent, firstPos - 1);
      final boolean roundBottom = !isCard(parent, lastPos + 1);
      final float top = first.getTop() + first.getTranslationY();
      final float bottom = last.getBottom() + last.getTranslationY();
      mRect.set(first.getLeft(), top, first.getRight(), bottom);
      final float t = roundTop ? mRadius : 0;
      final float b = roundBottom ? mRadius : 0;
      mPath.reset();
      mPath.addRoundRect(mRect, new float[] {t, t, t, t, b, b, b, b}, Path.Direction.CW);
      c.drawPath(mPath, mPaint);
      i = j + 1;
    }
  }
}
