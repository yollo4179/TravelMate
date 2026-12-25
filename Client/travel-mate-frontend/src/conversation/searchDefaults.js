// Starting values for the search panel only.
// Allowed radius bounds are not defined here; they come from GET /api/v1/conversation/options.
export const SearchDefaults = Object.freeze({
  // The place data covers Seoul, so the starting pin is 서울시청.
  CENTER: Object.freeze({ latitude: 37.5666, longitude: 126.9784 }),
  RADIUS_METERS: 2000,
  RADIUS_STEP_METERS: 100,
})
