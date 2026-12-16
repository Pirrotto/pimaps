package app.pimaps.next

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay

@Composable
internal fun BoxScope.MapCredit(dark: Boolean, kind: MapKind, visible: Boolean, open: () -> Unit) {
    val opacity = remember(kind) { Animatable(1f) }
    LaunchedEffect(visible,kind) {
        if (visible && opacity.value > 0f) {
            opacity.snapTo(1f)
            delay(5000)
            opacity.animateTo(0f,tween(2000))
        }
    }
    val ink = if (dark || kind == MapKind.PHOTO) Color.White else Color.Black
    val halo = if (dark || kind == MapKind.PHOTO) Color.Black else Color.White
    val type = TextStyle(color = ink,fontWeight = FontWeight.SemiBold,fontSize = 11.sp,
        lineHeight = 13.sp,shadow = Shadow(halo,blurRadius = 4f))
    Row(Modifier.align(Alignment.BottomStart).clickable(onClickLabel = "Crediti e licenze",onClick = open)
        .heightIn(min = 30.dp).padding(horizontal = 9.dp),verticalAlignment = Alignment.CenterVertically) {
        Text("ⓘ",style = type,fontSize = 17.sp)
        Text("  © OpenMapTiles.org",style = type)
        Column {
            if (kind != MapKind.ROAD) Text(if (kind == MapKind.PHOTO) "  NASA · ©swisstopo" else "  Mapzen",style = type)
            if (opacity.value > 0f) Text("  ·  © OpenStreetMap",style = type,
                modifier = Modifier.graphicsLayer { alpha = opacity.value })
        }
    }
}

internal const val terrainCredit = """Mapzen · Terrain Tiles
ArcticDEM terrain data DEM(s) were created from DigitalGlobe, Inc., imagery and funded under National Science Foundation awards 1043681, 1559691, and 1542736.
Australia terrain data © Commonwealth of Australia (Geoscience Australia) 2017.
Austria terrain data © offene Daten Österreichs – Digitales Geländemodell (DGM) Österreich.
Canada terrain data contains information licensed under the Open Government Licence – Canada.
Europe terrain data produced using Copernicus data and information funded by the European Union - EU-DEM layers.
Global ETOPO1 terrain data U.S. National Oceanic and Atmospheric Administration.
Mexico terrain data source: INEGI, Continental relief, 2016.
New Zealand terrain data Copyright 2011 Crown copyright (c) Land Information New Zealand and the New Zealand Government (All rights reserved).
Norway terrain data © Kartverket.
United Kingdom terrain data © Environment Agency copyright and/or database right 2015. All rights reserved.
United States 3DEP (formerly NED) and global GMTED2010 and SRTM terrain data courtesy of the U.S. Geological Survey."""
