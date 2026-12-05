package app.organicmaps.car.screens;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.CarContext;
import androidx.car.app.constraints.ConstraintManager;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import androidx.core.graphics.drawable.IconCompat;
import app.organicmaps.R;
import app.organicmaps.car.renderer.Renderer;
import app.organicmaps.car.screens.base.BaseMapScreen;
import app.organicmaps.car.screens.search.SearchScreen;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.routing.PiMapsGoogleTraffic;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.routing.CarDirection;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.util.StringUtils;
import java.text.DateFormat;
import java.util.Date;

/**
 * PiMaps: "Route" screen in Android Auto, opened from the navigation buttons. First the trip (time, distance,
 * arrival and traffic delay), then "Add stop", then the next turns with their distance and street. Short by design:
 * the host limits list length while driving, and only the nearest turns are useful at a glance.
 */
public class RouteScreen extends BaseMapScreen
{
  private static final int MAX_TURNS = 12;

  public RouteScreen(@NonNull CarContext carContext, @NonNull Renderer surfaceRenderer)
  {
    super(carContext, surfaceRenderer);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final MapWithContentTemplate.Builder builder = new MapWithContentTemplate.Builder();
    builder.setMapController(UiHelpers.createMapController(getCarContext(), getSurfaceRenderer()));
    builder.setContentTemplate(createList());
    return builder.build();
  }

  @NonNull
  private ListTemplate createList()
  {
    final CarContext ctx = getCarContext();
    final Header header =
        new Header.Builder().setStartHeaderAction(Action.BACK).setTitle(ctx.getString(R.string.pimaps_route_title)).build();

    int limit = 6;
    try
    {
      limit = ctx.getCarService(ConstraintManager.class).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST);
    }
    catch (Exception ignored)
    {
      // Older hosts: keep the conservative default.
    }

    final ItemList.Builder list = new ItemList.Builder();
    int rows = 0;

    final RoutingInfo info = Framework.nativeGetRouteFollowingInfo();
    final Row summary = createSummary(info);
    if (summary != null)
    {
      list.addItem(summary);
      rows++;
    }

    list.addItem(new Row.Builder()
                     .setTitle(ctx.getString(R.string.pimaps_add_stop))
                     .setImage(icon(R.drawable.ic_pimaps_add_stop))
                     .setOnClickListener(
                         () -> getScreenManager().push(new SearchScreen.Builder(ctx, getSurfaceRenderer()).build()))
                     .build());
    rows++;

    final String[] turns = Framework.nativeGetUpcomingTurns(MAX_TURNS);
    final CarDirection[] directions = CarDirection.values();
    for (String turn : turns)
    {
      if (rows >= limit)
        break;
      final String[] parts = turn.split("\\|", 4);
      if (parts.length < 4)
        continue;
      final double meters;
      final int dirIndex;
      final int exit;
      try
      {
        meters = Double.parseDouble(parts[0]);
        dirIndex = Integer.parseInt(parts[1]);
        exit = Integer.parseInt(parts[2]);
      }
      catch (NumberFormatException e)
      {
        continue;
      }
      if (dirIndex < 0 || dirIndex >= directions.length)
        continue;
      final CarDirection dir = directions[dirIndex];
      String title = parts[3];
      if (title.isEmpty())
        title = ctx.getString(dir == CarDirection.REACHED_YOUR_DESTINATION ? R.string.pimaps_route_arrival
                                                                            : R.string.pimaps_route_turn);
      if (exit > 0 && (dir == CarDirection.ENTER_ROUND_ABOUT || dir == CarDirection.LEAVE_ROUND_ABOUT))
        title = ctx.getString(R.string.pimaps_route_exit, exit) + " · " + title;
      final Row.Builder row = new Row.Builder().setTitle(title).addText(
          StringUtils.nativeFormatDistance(meters).toString(ctx));
      if (dir.getTurnRes() != 0)
        row.setImage(icon(dir.getTurnRes()));
      list.addItem(row.build());
      rows++;
    }

    return new ListTemplate.Builder().setHeader(header).setSingleList(list.build()).build();
  }

  @Nullable
  private Row createSummary(@Nullable RoutingInfo info)
  {
    if (info == null || info.distToTarget == null)
      return null;
    final CarContext ctx = getCarContext();
    final int minutes = Math.max(1, Math.round(info.totalTimeInSeconds / 60f));
    final String arrival = DateFormat.getTimeInstance(DateFormat.SHORT)
                               .format(new Date(System.currentTimeMillis() + info.totalTimeInSeconds * 1000L));
    final Row.Builder row = new Row.Builder().setTitle(
        ctx.getString(R.string.pimaps_route_summary, minutes, info.distToTarget.toString(ctx), arrival));
    final boolean hasStops = info.indexOfNextStop > 0;
    final int delayMin = Math.round(
        PiMapsGoogleTraffic.get().effectiveDelaySec(Framework.nativeGetTrafficDelaySeconds(), hasStops) / 60f);
    if (delayMin >= 1)
      row.addText(ctx.getString(R.string.pimaps_traffic_delay, delayMin));
    row.setImage(icon(CarDirection.REACHED_YOUR_DESTINATION.getTurnRes()));
    return row.build();
  }

  @NonNull
  private CarIcon icon(int res)
  {
    return new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), res)).build();
  }
}
