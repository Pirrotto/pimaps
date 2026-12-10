package app.organicmaps.routing;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;
import app.organicmaps.R;
import app.organicmaps.util.PiMapsMotion;
import app.organicmaps.util.ThemeUtils;
import com.google.android.material.card.MaterialCardView;
import java.util.Collections;
import java.util.List;

/**
 * PiMaps (alternative routes): the horizontal list of route cards in the phone's route preview. Only display and
 * taps; the options and the selection live in PiMapsRouteOptions (shared with Android Auto). Shown only when there
 * is more than one route; then it replaces the time line of the panel (|timeLine|). Animations use transform and
 * opacity only, none with reduced motion; in Eco mode the cards are opaque.
 */
public final class PiMapsRouteOptionsView implements PiMapsRouteOptions.Listener
{
  private static final float SELECTED_SCALE = 1.0f;
  private static final float OTHER_SCALE = 0.96f;
  private static final float OTHER_ALPHA = 0.85f;

  @NonNull
  private final RecyclerView mList;
  @Nullable
  private final View mTimeLine;
  @NonNull
  private final Adapter mAdapter = new Adapter();

  public PiMapsRouteOptionsView(@NonNull RecyclerView list, @Nullable View timeLine)
  {
    mList = list;
    mTimeLine = timeLine;
    mList.setAdapter(mAdapter);
    mList.setItemAnimator(null);  // Our own transform/opacity animation; no default size changes.
    // PiMaps: while the cards are dragged, the core does not move the selection to the fastest route; it does at
    // the end of the gesture, so no other route gets selected under the finger.
    mList.addOnScrollListener(new RecyclerView.OnScrollListener() {
      @Override
      public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState)
      {
        app.organicmaps.sdk.Framework.nativeSetRouteOptionsHeld(newState == RecyclerView.SCROLL_STATE_DRAGGING);
      }
    });
    mList.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
      @Override
      public void onViewAttachedToWindow(@NonNull View v)
      {
        PiMapsRouteOptions.get().addListener(PiMapsRouteOptionsView.this);
      }

      @Override
      public void onViewDetachedFromWindow(@NonNull View v)
      {
        PiMapsRouteOptions.get().removeListener(PiMapsRouteOptionsView.this);
        app.organicmaps.sdk.Framework.nativeSetRouteOptionsHeld(false);
      }
    });
    if (mList.isAttachedToWindow())
      PiMapsRouteOptions.get().addListener(this);
  }

  /** The panel showed the route details again: keep the list in front of the time line. */
  public void refresh()
  {
    onRouteOptionsChanged(PiMapsRouteOptions.get().getOptions(), PiMapsRouteOptions.get().getSelected());
  }

  @Override
  public void onRouteOptionsChanged(@NonNull List<PiMapsRouteOptions.Option> options, int selected)
  {
    final boolean show = options.size() > 1 && RoutingControllerHolder.isPlanningVehicle();
    mList.setVisibility(show ? View.VISIBLE : View.GONE);
    if (mTimeLine != null && show)
      mTimeLine.setVisibility(View.GONE);
    mAdapter.update(show ? options : Collections.emptyList(), selected);
  }

  /** Small indirection so the view does not depend on the routing controller's API in many places. */
  private static final class RoutingControllerHolder
  {
    static boolean isPlanningVehicle()
    {
      final app.organicmaps.sdk.routing.RoutingController rc = app.organicmaps.sdk.routing.RoutingController.get();
      return rc.isPlanning() && rc.isVehicleRouterType();
    }
  }

  private final class Adapter extends RecyclerView.Adapter<CardHolder>
  {
    @NonNull
    private List<PiMapsRouteOptions.Option> mItems = Collections.emptyList();
    private int mSelected;

    void update(@NonNull List<PiMapsRouteOptions.Option> items, int selected)
    {
      final int oldSize = mItems.size();
      final int oldSelected = mSelected;
      mItems = items;
      mSelected = selected;
      // Options only get added at the end while the preview is open: the cards already there keep their place,
      // so the user's finger never finds another route under it.
      if (items.size() >= oldSize && oldSize > 0)
      {
        notifyItemRangeChanged(0, oldSize, oldSelected != selected ? null : Boolean.TRUE);
        if (items.size() > oldSize)
          notifyItemRangeInserted(oldSize, items.size() - oldSize);
      }
      else
      {
        notifyDataSetChanged();
      }
    }

    @NonNull
    @Override
    public CardHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
      final View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.pimaps_route_option_card, parent, false);
      return new CardHolder((MaterialCardView) v);
    }

    @Override
    public void onBindViewHolder(@NonNull CardHolder holder, int position)
    {
      holder.bind(mItems.get(position), position == mSelected);
    }

    @Override
    public int getItemCount()
    {
      return mItems.size();
    }
  }

  private static final class CardHolder extends RecyclerView.ViewHolder
  {
    @NonNull
    private final MaterialCardView mCard;
    private final TextView mLabel;
    private final TextView mDuration;
    private final TextView mDetails;
    private final TextView mDelay;
    private final ImageView mToll;
    private final ImageView mMotorway;
    private final ImageView mFerry;
    private boolean mWasSelected;

    CardHolder(@NonNull MaterialCardView card)
    {
      super(card);
      mCard = card;
      mLabel = card.findViewById(R.id.pimaps_route_label);
      mDuration = card.findViewById(R.id.pimaps_route_duration);
      mDetails = card.findViewById(R.id.pimaps_route_details);
      mDelay = card.findViewById(R.id.pimaps_route_delay);
      mToll = card.findViewById(R.id.pimaps_route_toll);
      mMotorway = card.findViewById(R.id.pimaps_route_motorway);
      mFerry = card.findViewById(R.id.pimaps_route_ferry);
    }

    void bind(@NonNull PiMapsRouteOptions.Option o, boolean selected)
    {
      final Context ctx = mCard.getContext();
      final String label = PiMapsRouteOptions.label(ctx, o);
      mLabel.setText(label.isEmpty() ? ctx.getString(R.string.pimaps_route_option_n, o.index + 1) : label);
      mDuration.setText(PiMapsRouteOptions.duration(ctx, o.timeSec));
      mDetails.setText(ctx.getString(R.string.pimaps_route_arrive_at, PiMapsRouteOptions.arrival(ctx, o)) + " · "
                       + PiMapsRouteOptions.distance(ctx, o));
      final String delay = PiMapsRouteOptions.delay(ctx, o);
      mDelay.setText(delay);
      mDelay.setVisibility(delay.isEmpty() ? View.GONE : View.VISIBLE);
      mDelay.setTextColor(delayColor(ctx, PiMapsRouteOptions.delayLevel(o)));
      mToll.setVisibility(o.toll ? View.VISIBLE : View.GONE);
      mMotorway.setVisibility(o.motorway ? View.VISIBLE : View.GONE);
      mFerry.setVisibility(o.ferry ? View.VISIBLE : View.GONE);
      mCard.setContentDescription(PiMapsRouteOptions.contentDescription(ctx, o));
      mCard.setSelected(selected);

      // Selected: the accent outline; Eco: opaque surface (no translucency to compose).
      final boolean eco = PiMapsMotion.isEco(ctx);
      mCard.setCardBackgroundColor(
          ContextCompat.getColor(ctx, eco ? R.color.pimaps_glass_opaque : R.color.pimaps_glass));
      mCard.setStrokeColor(selected ? ThemeUtils.getColor(ctx, androidx.appcompat.R.attr.colorPrimary)
                                    : ContextCompat.getColor(ctx, R.color.pimaps_glass_stroke));
      mCard.setStrokeWidth(ctx.getResources().getDimensionPixelSize(
          selected ? R.dimen.pimaps_route_card_stroke_selected : R.dimen.pimaps_route_card_stroke));

      final float scale = selected ? SELECTED_SCALE : OTHER_SCALE;
      final float alpha = selected ? 1f : OTHER_ALPHA;
      if (PiMapsMotion.isReduced(ctx) || mWasSelected == selected)
      {
        mCard.animate().cancel();
        mCard.setScaleX(scale);
        mCard.setScaleY(scale);
        mCard.setAlpha(alpha);
      }
      else
      {
        mCard.animate().scaleX(scale).scaleY(scale).alpha(alpha).setDuration(180).start();
      }
      mWasSelected = selected;

      mCard.setOnClickListener(v -> {
        PiMapsMotion.pressFeedback(v);
        PiMapsRouteOptions.get().select(o.index);
      });
    }

    private static int delayColor(@NonNull Context ctx, int level)
    {
      if (level == PiMapsRouteOptions.DELAY_RED)
        return ContextCompat.getColor(ctx, R.color.pimaps_delay_text);
      if (level == PiMapsRouteOptions.DELAY_AMBER)
        return ContextCompat.getColor(ctx, R.color.pimaps_delay_amber);
      return ThemeUtils.getColor(ctx, android.R.attr.textColorSecondary);
    }
  }
}
