package com.metranos.trainradar;

/**
 * What the canvas over a map (SceneOverlay) and the tiles drawn over the
 * app's own map need from it: the zoom, and where a screen point is.
 * Google's map and MapLibre's (OsmMapView) both give them.
 */
interface SceneCamera {
    /** The zoom on Google's scale (MapLibre's plus one). */
    double googleZoom();

    /** The map's turn, degrees clockwise from north; 0 for a map that is never turned. */
    default float bearing() {
        return 0f;
    }

    /** The latitude and longitude at a screen point (pixels), or null before the first layout. */
    double[] at(int x, int y);
}
