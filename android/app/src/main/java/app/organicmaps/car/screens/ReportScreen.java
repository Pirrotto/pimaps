package app.organicmaps.car.screens;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.GridItem;
import androidx.car.app.model.GridTemplate;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import androidx.core.graphics.drawable.IconCompat;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.car.renderer.Renderer;
import app.organicmaps.car.screens.base.BaseMapScreen;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.routing.PiMapsIncidents;

/**
 * PiMaps: report an incident from Android Auto. One tap saves it at the current position (kept on this phone).
 */
public class ReportScreen extends BaseMapScreen
{
  public ReportScreen(@NonNull CarContext carContext, @NonNull Renderer surfaceRenderer)
  {
    super(carContext, surfaceRenderer);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final MapWithContentTemplate.Builder builder = new MapWithContentTemplate.Builder();
    builder.setMapController(UiHelpers.createMapController(getCarContext(), getSurfaceRenderer()));
    builder.setContentTemplate(createGrid());
    return builder.build();
  }

  @NonNull
  private GridTemplate createGrid()
  {
    final Header header = new Header.Builder()
                              .setStartHeaderAction(Action.BACK)
                              .setTitle(getCarContext().getString(R.string.pimaps_report_title))
                              .build();
    final ItemList.Builder list = new ItemList.Builder();
    for (int kind : PiMapsIncidents.get().reportableKinds(getCarContext()))
      list.addItem(createItem(kind));
    return new GridTemplate.Builder().setHeader(header).setSingleList(list.build()).build();
  }

  @NonNull
  private GridItem createItem(int kind)
  {
    final GridItem.Builder item = new GridItem.Builder();
    item.setTitle(getCarContext().getString(PiMapsIncidents.titleRes(kind)));
    item.setImage(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), PiMapsIncidents.iconRes(kind)))
                      .build(),
                  GridItem.IMAGE_TYPE_LARGE);
    item.setOnClickListener(() -> report(kind));
    return item.build();
  }

  private void report(int kind)
  {
    final boolean ok = PiMapsIncidents.get().report(
        getCarContext(), kind, MwmApplication.from(getCarContext()).getLocationHelper().getSavedLocation());
    final String title = getCarContext().getString(PiMapsIncidents.titleRes(kind));
    CarToast
        .makeText(getCarContext(),
                  ok ? getCarContext().getString(R.string.pimaps_report_saved, title)
                     : getCarContext().getString(R.string.pimaps_report_no_location),
                  CarToast.LENGTH_SHORT)
        .show();
    getScreenManager().pop();
  }
}
