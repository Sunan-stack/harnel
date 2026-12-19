package com.hermes.mobile.ui

/**
 * 这台设备的 WebView 把视口高度单位（vh/dvh）算成 0，导致 dsh 的整页布局塌陷。
 * 这里在页面加载完成后把样式表里的 vh 换算成基于 `--dsh-vh-unit` 的 calc，
 * 并给 html/body/#root 明确的像素高度；窗口尺寸变化（键盘弹出等）时自动重算。
 */
internal const val VH_FIX_JS = """
(function () {
  if (window.__dshVhFix) { window.__dshVhFix(); return 'reapplied'; }
  var applying = false;
  var timer = null;

  function convert(value) {
    return value.replace(/(-?\d*\.?\d+)(dvh|svh|lvh|vh)\b/g, function (m, n) {
      return 'calc(' + n + ' * var(--dsh-vh-unit))';
    });
  }

  function fixStyle(style) {
    var props = [];
    for (var i = 0; i < style.length; i++) props.push(style[i]);
    for (var j = 0; j < props.length; j++) {
      var prop = props[j];
      var value = style.getPropertyValue(prop);
      if (!value || value.indexOf('vh') < 0) continue;
      style.setProperty(prop, convert(value), style.getPropertyPriority(prop));
    }
  }

  function walk(rules) {
    for (var i = 0; i < rules.length; i++) {
      var rule = rules[i];
      if (rule.style) fixStyle(rule.style);
      if (rule.cssRules) { try { walk(rule.cssRules); } catch (e) {} }
    }
  }

  function apply() {
    var height = window.innerHeight || document.documentElement.clientHeight || 0;
    if (!height) return false;
    applying = true;
    try {
      document.documentElement.style.setProperty('--dsh-vh-unit', (height / 100) + 'px');
      for (var i = 0; i < document.styleSheets.length; i++) {
        try { walk(document.styleSheets[i].cssRules); } catch (e) {}
      }
      var inline = document.querySelectorAll('[style]');
      for (var k = 0; k < inline.length; k++) {
        var raw = inline[k].getAttribute('style');
        if (raw && raw.indexOf('vh') >= 0) inline[k].setAttribute('style', convert(raw));
      }
      var targets = [document.documentElement, document.body, document.getElementById('root')];
      for (var t = 0; t < targets.length; t++) {
        if (targets[t]) targets[t].style.setProperty('height', height + 'px', 'important');
      }
      // 绝对定位的浮层（设置、弹窗）以初始包含块为参照，而这里它的高度是 0；
      // 让 body 成为定位容器后，inset:0 的浮层就能拿到正确高度
      document.body.style.position = 'relative';
    } finally {
      applying = false;
    }
    return true;
  }

  window.__dshVhFix = apply;
  apply();
  window.addEventListener('resize', apply);
  // 运行期新增的样式（插件注入）也要再扫一遍
  new MutationObserver(function (records) {
    if (applying) return;
    if (timer) clearTimeout(timer);
    timer = setTimeout(apply, 150);
  }).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['style'] });
  return 'applied';
})();
"""
