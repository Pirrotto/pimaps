package app.organicmaps.car.screens;

import androidx.annotation.DrawableRes;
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
import app.organicmaps.R;
import app.organicmaps.car.renderer.Renderer;
import app.organicmaps.car.screens.base.BaseMapScreen;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.util.HomeWork;

/**
 * PiMaps: "Home" and "Work" tiles in Android Auto. Opens the place card, from which navigation starts.
 */
public class HomeWorkScreen extends BaseMapScreen
{
  public HomeWorkScreen(@NonNull CarContext carContext, @NonNull Renderer surfaceRenderer)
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
                              .setTitle(getCarContext().getString(R.string.pimaps_home_work))
                              .build();
    final ItemList.Builder list = new ItemList.Builder();
    list.addItem(createItem(HomeWork.HOME, R.drawable.ic_pimaps_home_car));
    list.addItem(createItem(HomeWork.WORK, R.drawable.ic_pimaps_work_car));
    return new GridTemplate.Builder().setHeader(header).setSingleList(list.build()).build();
  }

  @NonNull
  private GridItem createItem(@NonNull String type, @DrawableRes int iconRes)
  {
    final GridItem.Builder item = new GridItem.Builder();
    item.setTitle(getCarContext().getString(HomeWork.labelRes(type)));
    item.setImage(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), iconRes)).build());
    item.setOnClickListener(() -> open(type));
    return item.build();
  }

  private void open(@NonNull String type)
  {
    final MapObject place = HomeWork.get(getCarContext(), type);
    if (place == null)
    {
      CarToast
          .makeText(getCarContext(),
                    HomeWork.HOME.equals(type) ? R.string.pimaps_home_not_set : R.string.pimaps_work_not_set,
                    CarToast.LENGTH_LONG)
          .show();
      return;
    }
    getScreenManager().push(new PlaceScreen.Builder(getCarContext(), getSurfaceRenderer()).setMapObject(place).build());
  }
}
