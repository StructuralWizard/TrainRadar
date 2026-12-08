// The map as main.js sees it (docs/plan-google-map.md, step 2): one
// interface, two implementations.
//
// - MapView: the present map, MapLibre GL JS, drawing everything itself.
// - GoogleMapView (js/nativemap.js): Google's native map under the page in
//   the Android app. It keeps a MapLibre map, hidden, as the model (the
//   layers' data, visibility, filters and styles, as map.js defines them)
//   and mirrors what that model would draw onto Google's map.
//
// main.js talks to the map only through the methods listed in INTERFACE
// (mapview.test.mjs checks it). Their names and arguments are MapLibre's, so
// the present map's behaviour is unchanged; `model` is the MapLibre map the
// page's layer definitions (map.js) and popups attach to.

/** Every method and property main.js may use on the map. */
export const INTERFACE = [
  // camera
  "getZoom",
  "getCenter",
  "getBounds",
  "isMoving",
  "project",
  "unproject",
  "flyTo",
  "easeTo",
  "jumpTo",
  "fitBounds",
  "panBy",
  // events
  "on",
  "once",
  "off",
  // the page around it
  "getContainer",
  "getCanvas",
  // sources, layers and what is drawn
  "getSource",
  "getLayer",
  "setLayoutProperty",
  "setPaintProperty",
  "setFilter",
  "queryRenderedFeatures",
  "isStyleLoaded",
  // the base map
  "setBasemap",
  "setLanguage",
  // MapLibre itself: the layer definitions (map.js) and popups
  "model",
];

export class MapView {
  /** @param ml a MapLibre map (js/map.js createMap) */
  constructor(ml, { setBasemap, setLanguage } = {}) {
    this.model = ml;
    this._setBasemap = setBasemap;
    this._setLanguage = setLanguage;
  }

  getZoom() {
    return this.model.getZoom();
  }
  getCenter() {
    return this.model.getCenter();
  }
  getBounds() {
    return this.model.getBounds();
  }
  isMoving() {
    return this.model.isMoving();
  }
  project(lngLat) {
    return this.model.project(lngLat);
  }
  unproject(point) {
    return this.model.unproject(point);
  }
  flyTo(options, eventData) {
    this.model.flyTo(options, eventData);
    return this;
  }
  easeTo(options, eventData) {
    this.model.easeTo(options, eventData);
    return this;
  }
  jumpTo(options, eventData) {
    this.model.jumpTo(options, eventData);
    return this;
  }
  fitBounds(bounds, options, eventData) {
    this.model.fitBounds(bounds, options, eventData);
    return this;
  }
  panBy(offset, options, eventData) {
    this.model.panBy(offset, options, eventData);
    return this;
  }

  on(...args) {
    this.model.on(...args);
    return this;
  }
  once(...args) {
    return this.model.once(...args);
  }
  off(...args) {
    this.model.off(...args);
    return this;
  }

  getContainer() {
    return this.model.getContainer();
  }
  getCanvas() {
    return this.model.getCanvas();
  }

  getSource(id) {
    return this.model.getSource(id);
  }
  getLayer(id) {
    return this.model.getLayer(id);
  }
  setLayoutProperty(id, name, value) {
    this.model.setLayoutProperty(id, name, value);
    return this;
  }
  setPaintProperty(id, name, value) {
    this.model.setPaintProperty(id, name, value);
    return this;
  }
  setFilter(id, filter) {
    this.model.setFilter(id, filter);
    return this;
  }
  queryRenderedFeatures(geometry, options) {
    return this.model.queryRenderedFeatures(geometry, options);
  }
  isStyleLoaded() {
    return this.model.isStyleLoaded();
  }

  /** "standard" or "satellite". */
  setBasemap(kind) {
    this._setBasemap?.(this.model, kind);
  }
  /** Place names in the app's language. */
  setLanguage(lang) {
    this._setLanguage?.(this.model, lang);
  }
}
