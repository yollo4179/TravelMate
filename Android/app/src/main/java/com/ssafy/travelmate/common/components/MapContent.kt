package com.ssafy.travelmate.common.components

import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kakao.vectormap.KakaoMap
import com.kakao.vectormap.KakaoMapReadyCallback
import com.kakao.vectormap.KakaoMapSdk
import com.kakao.vectormap.LatLng
import com.kakao.vectormap.MapAuthException
import com.kakao.vectormap.MapLifeCycleCallback
import com.kakao.vectormap.MapView
import com.kakao.vectormap.RenderViewException
import com.kakao.vectormap.camera.CameraUpdateFactory
import com.kakao.vectormap.label.LabelOptions
import com.kakao.vectormap.label.LabelStyle
import com.kakao.vectormap.label.LabelStyles
import com.kakao.vectormap.shape.MapPoints
import com.kakao.vectormap.shape.PolylineOptions
import com.ssafy.travelmate.data.remote.dto.requests.plan.Coordinate
import com.ssafy.travelmate.data.remote.dto.responses.place.PlaceSearchResponse
import com.ssafy.travelmate.util.states.MapStatus

data class MapMarker(val placeId: Long, val coordinate: Coordinate)

@Composable
fun MapContent(
    modifier: Modifier,
    pins: List<Pair<Double, Double>> = emptyList(),
    places: List<PlaceSearchResponse> = emptyList(),
    selectedPlaceId: Long? = null,
    focusCoordinate: Coordinate? = null,
    radiusMeters: Int? = null,
    onPinAdded: (Double, Double) -> Unit = { _, _ -> },
    onPlaceSelected: (Long) -> Unit = {},
    onStatusChanged: (MapStatus) -> Unit = {},
    markers: List<MapMarker> = emptyList(),
    routePath: List<Coordinate> = emptyList(),
    onPinMoved: ((Double, Double) -> Unit)? = null,
    onUnavailable: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember(context) {
        try {
            if (KakaoMapSdk.isInitialized()) MapView(context) else null
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }
    if (mapView == null) {
        LaunchedEffect(Unit) {
            onStatusChanged(MapStatus.ERROR)
            onUnavailable("이 기기에서 카카오 지도를 초기화하지 못했습니다.")
        }
        return
    }
    var kakaoMap by remember { mutableStateOf<KakaoMap?>(null) }
    val currentOnPinAdded by rememberUpdatedState(onPinAdded)
    val currentOnPinMoved by rememberUpdatedState(onPinMoved)
    val currentOnPlaceSelected by rememberUpdatedState(onPlaceSelected)
    val currentOnStatusChanged by rememberUpdatedState(onStatusChanged)
    val currentOnUnavailable by rememberUpdatedState(onUnavailable)

    DisposableEffect(mapView, lifecycle) {
        fun reportError(message: String) {
            kakaoMap = null
            currentOnStatusChanged(MapStatus.ERROR)
            currentOnUnavailable(message)
        }
        currentOnStatusChanged(MapStatus.LOADING)
        val started = try {
            mapView.start(
                object : MapLifeCycleCallback() {
                    override fun onMapDestroy() { kakaoMap = null }
                    override fun onMapError(error: Exception) {
                        reportError(mapFailureMessage(error))
                    }
                },
                object : KakaoMapReadyCallback() {
                    override fun getPosition(): LatLng = LatLng.from(37.5665, 126.9780)
                    override fun onMapReady(map: KakaoMap) {
                        kakaoMap = map
                        map.setOnLabelClickListener { _, _, label ->
                            val placeId = label.tag as? Long
                            if (placeId != null) currentOnPlaceSelected(placeId)
                            placeId != null
                        }
                        if (currentOnPinMoved != null) {
                            map.setOnTerrainClickListener { _, position, _ ->
                                currentOnPinMoved?.invoke(position.latitude, position.longitude)
                            }
                        } else {
                            map.setOnTerrainLongClickListener { _, position, _ ->
                                currentOnPinAdded(position.latitude, position.longitude)
                            }
                        }
                        currentOnStatusChanged(MapStatus.READY)
                    }
                }
            )
            true
        } catch (failure: Exception) {
            reportError(mapFailureMessage(failure))
            false
        } catch (_: LinkageError) {
            reportError("이 기기에서 카카오 지도를 실행할 수 없습니다.")
            false
        }
        if (!started) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.resume()
                Lifecycle.Event.ON_PAUSE -> mapView.pause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.resume()
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.finish()
            kakaoMap = null
        }
    }

    LaunchedEffect(kakaoMap, pins, places, markers, selectedPlaceId) {
        val layer = kakaoMap?.labelManager?.layer ?: return@LaunchedEffect
        layer.removeAll()
        val defaultStyle = LabelStyles.from(LabelStyle.from(android.R.drawable.ic_menu_mylocation))
        val selectedStyle = LabelStyles.from(LabelStyle.from(android.R.drawable.star_big_on))
        pins.forEach { (latitude, longitude) ->
            layer.addLabel(LabelOptions.from(LatLng.from(latitude, longitude)).setStyles(defaultStyle))
        }
        val markerStyle = if (markers.isEmpty()) defaultStyle else {
            LabelStyles.from(LabelStyle.from(android.R.drawable.ic_menu_myplaces))
        }
        places.forEach { place ->
            val position = place.mapPosition() ?: return@forEach
            layer.addLabel(
                LabelOptions.from(position)
                    .setStyles(if (place.placeId == selectedPlaceId) selectedStyle else defaultStyle)
                    .setTag(place.placeId)
                    .setClickable(true)
            )
        }
        markers.forEach { marker ->
            val position = LatLng.from(marker.coordinate.lat, marker.coordinate.lon)
            layer.addLabel(
                LabelOptions.from(position)
                    .setStyles(if (marker.placeId == selectedPlaceId) selectedStyle else markerStyle)
                    .setTag(marker.placeId)
                    .setClickable(true)
            )
        }
    }
    LaunchedEffect(kakaoMap, places, selectedPlaceId) {
        val map = kakaoMap ?: return@LaunchedEffect
        val selectedPosition = places.firstOrNull { it.placeId == selectedPlaceId }?.mapPosition()
        val coordinates = places.mapNotNull { it.mapPosition() }
        if (coordinates.isEmpty()) return@LaunchedEffect
        if (selectedPosition != null) {
            map.moveCamera(CameraUpdateFactory.newCenterPosition(selectedPosition))
        } else {
            map.moveCamera(CameraUpdateFactory.fitMapPoints(coordinates.toTypedArray(), 100))
        }
    }
    LaunchedEffect(kakaoMap, pins) {
        val map = kakaoMap ?: return@LaunchedEffect
        if (pins.isNotEmpty() && places.isEmpty() && focusCoordinate == null) {
            map.moveCamera(CameraUpdateFactory.fitMapPoints(
                pins.map { LatLng.from(it.first, it.second) }.toTypedArray(),
                50
            ))
        }
    }
    LaunchedEffect(kakaoMap, focusCoordinate, radiusMeters, routePath, markers) {
        val map = kakaoMap ?: return@LaunchedEffect
        val center = focusCoordinate ?: return@LaunchedEffect
        val layer = map.shapeManager?.layer
        layer?.removeAll()
        if (radiusMeters == null) {
            val points = if (routePath.size >= 2) {
                routePath.map { LatLng.from(it.lat, it.lon) }.also { layer?.addRoute(it) }
            } else {
                (listOf(LatLng.from(center.lat, center.lon)) +
                    markers.map { LatLng.from(it.coordinate.lat, it.coordinate.lon) }).distinct()
            }
            if (points.size == 1) map.moveCamera(CameraUpdateFactory.newCenterPosition(points.first()))
            else map.moveCamera(CameraUpdateFactory.fitMapPoints(points.toTypedArray(), 100))
            return@LaunchedEffect
        }
        val radius = radiusMeters
        val angularRadius = radius / 6371000.0
        val latitude = Math.toRadians(center.lat)
        val longitude = Math.toRadians(center.lon)
        val boundary = (0..72).map { index ->
            val bearing = 2 * Math.PI * index / 72
            val ringLatitude = kotlin.math.asin(
                kotlin.math.sin(latitude) * kotlin.math.cos(angularRadius)
                    + kotlin.math.cos(latitude) * kotlin.math.sin(angularRadius) * kotlin.math.cos(bearing)
            )
            val ringLongitude = longitude + kotlin.math.atan2(
                kotlin.math.sin(bearing) * kotlin.math.sin(angularRadius) * kotlin.math.cos(latitude),
                kotlin.math.cos(angularRadius) - kotlin.math.sin(latitude) * kotlin.math.sin(ringLatitude)
            )
            LatLng.from(Math.toDegrees(ringLatitude), Math.toDegrees(ringLongitude))
        }
        layer?.apply {
            addPolygon(com.kakao.vectormap.shape.PolygonOptions.from(
                MapPoints.fromLatLng(boundary),
                com.kakao.vectormap.shape.PolygonStyles.from(0x220878F9, 3f, 0xFF0878F9.toInt())
            ))
            if (routePath.size >= 2) {
                val points = routePath.map { LatLng.from(it.lat, it.lon) }
                addRoute(points)
                map.moveCamera(CameraUpdateFactory.fitMapPoints(points.toTypedArray(), 24))
                return@LaunchedEffect
            }
        }
        map.moveCamera(CameraUpdateFactory.fitMapPoints(boundary.toTypedArray(), 24))
    }
    AndroidView(
        factory = { viewContext ->
            if (onPinMoved == null) mapView else {
                // 지도를 누른 동안에는 바깥 설정 화면이 같은 드래그를 가로채지 않게 한다.
                object : FrameLayout(viewContext) {
                    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                                parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        return super.dispatchTouchEvent(event)
                    }
                }.apply {
                    addView(mapView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
            }
        },
        modifier = modifier
    )
}

private fun com.kakao.vectormap.shape.ShapeLayer.addRoute(points: List<LatLng>) {
    addPolyline(PolylineOptions.from(MapPoints.fromLatLng(points), 5f, 0xD93478F6.toInt()))
}

private fun mapFailureMessage(error: Exception): String {
    if (error is RenderViewException) return "이 기기에서 지도를 그릴 수 없습니다."
    return when ((error as? MapAuthException)?.errorCode) {
        MapAuthException.APP_KEY_INVALID_ERROR -> "카카오 지도 인증에 실패했습니다."
        MapAuthException.CONNECT_INITIATE_FAILURE,
        MapAuthException.CONNECT_ERROR,
        MapAuthException.CONNECT_TIMEOUT_EXCEPTION,
        MapAuthException.SOCKET_TIMEOUT_EXCEPTION -> "지도 서버에 연결하지 못했습니다."
        MapAuthException.RENDER_VIEW_FAILURE -> "이 기기에서 지도를 그릴 수 없습니다."
        else -> "카카오 지도를 불러오지 못했습니다."
    }
}

private fun PlaceSearchResponse.mapPosition(): LatLng? {
    val placeLatitude = latitude ?: return null
    val placeLongitude = longitude ?: return null
    if (placeLatitude !in -90.0..90.0 || placeLongitude !in -180.0..180.0) return null
    return LatLng.from(placeLatitude, placeLongitude)
}
