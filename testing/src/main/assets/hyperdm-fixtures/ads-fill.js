// Synthetic ad-dependency filler for the "player with ad dependency" fixture.
// Served by the loopback fixture server from cdn.media.test.
//
// The player page treats this resource as a controlled dependency: when it is
// delivered, the player becomes ready; when the guard blocks it (or the fixture is
// launched with `?variant=blocked`), the player stays in a waiting state.
(function () {
  'use strict';
  window.__hyperdmAdFillDelivered = true;
  // Quiet marker for the request log and diagnostics. No real ad network is involved.
})();
