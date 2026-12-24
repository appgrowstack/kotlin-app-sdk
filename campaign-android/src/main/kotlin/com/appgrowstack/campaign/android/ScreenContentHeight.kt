package com.appgrowstack.campaign.android

internal object RemoteScreenContentHeight {
    const val OBJECT: String = "agsScreenHeight"

    const val SCRIPT: String = """
(function () {
  var start = function () {
    var handler = window.$OBJECT;
    var body = document.body;
    if (!handler || !body || typeof ResizeObserver !== 'function') { return; }
    var last = 0;
    var measure = function () {
      var bottom = 0;
      for (var i = 0; i < body.children.length; i++) {
        bottom = Math.max(bottom, body.children[i].getBoundingClientRect().bottom);
      }
      var height = Math.ceil(bottom + window.scrollY);
      if (height > 0 && height !== last) { last = height; handler.postMessage(String(height)); }
    };
    var observer = new ResizeObserver(measure);
    for (var i = 0; i < body.children.length; i++) { observer.observe(body.children[i]); }
    new MutationObserver(function (records) {
      records.forEach(function (record) {
        record.addedNodes.forEach(function (node) { if (node.nodeType === 1) { observer.observe(node); } });
      });
      measure();
    }).observe(body, { childList: true });
  };
  if (document.readyState === 'loading') { document.addEventListener('DOMContentLoaded', start); } else { start(); }
})();
"""

    const val NO_SCROLL_SCRIPT: String =
        "document.documentElement.style.overflow='hidden';if(document.body){document.body.style.overflow='hidden';}window.scrollTo(0,0);"

    fun parse(data: String?): Double? = data?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
}
