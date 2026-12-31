(function (G) {
  const input = G.__input, parts = [];
  delete G.__input;
  let canvasSize = null, matrix = [1, 0, 0, 1, 0, 0], shade = 1;

  function area(x, y, w, h, isThing) {
    return Object.freeze({ x, y, left: x, top: y, width: w, height: h, right: x + w, bottom: y + h, centerX: x + w / 2, centerY: y + h / 2, isThing: !!isThing });
  }
  const isArea = v => v !== null && typeof v === 'object' && 'centerX' in v && 'left' in v;
  function number(value, what) {
    const n = typeof value === 'string' && value.trim() !== '' ? Number(value) : value;
    if (typeof n !== 'number' || !isFinite(n)) throw new Error(what + ' is not a number');
    return Math.round(n * 100) / 100;
  }
  function numbers(tool, names, values) { return names.map((name, i) => number(values[i], tool + ': ' + name)); }
  function points(tool, list) {
    if (!Array.isArray(list)) throw new Error(tool + ': needs a list of points such as [[10, 20], [30, 40]]');
    const flat = typeof list[0] === 'number' ? list.reduce((all, v, i) => (i % 2 ? all[all.length - 1].push(v) : all.push([v]), all), []) : list;
    const found = flat.map((p, i) => Array.isArray(p) ? numbers(tool, ['x of point ' + (i + 1), 'y of point ' + (i + 1)], p) : numbers(tool, ['x of point ' + (i + 1), 'y of point ' + (i + 1)], [p && p.x, p && p.y]));
    if (found.length < 2) throw new Error(tool + ': needs at least two points');
    return found;
  }

  function look(style, isOpen) {
    const s = typeof style === 'string' ? (isOpen ? { stroke: style } : { fill: style }) : (style || {});
    const pick = (...names) => { for (const n of names) if (s[n] !== undefined && s[n] !== null) return s[n]; };
    const out = {};
    let fill = pick('fill', isOpen ? '' : 'color'), stroke = pick('stroke', isOpen ? 'color' : '');
    if (isOpen && stroke === undefined) stroke = 'orange';
    if (!isOpen && fill === undefined && stroke === undefined) stroke = 'orange';
    out.fill = fill === undefined ? 'none' : String(fill);
    if (stroke !== undefined) out.stroke = String(stroke);
    const width = pick('width', 'lineWidth', 'strokeWidth', 'stroke-width');
    out['stroke-width'] = String(width === undefined ? (canvasSize ? 4 : 5) : Math.max(0, number(width, 'width')));
    const opacity = pick('opacity', 'alpha');
    const seen = (opacity === undefined ? 1 : Math.min(1, Math.max(0, number(opacity, 'opacity')))) * shade;
    if (seen !== 1) out.opacity = String(seen);
    const radius = pick('radius', 'rx', 'cornerRadius');
    if (radius !== undefined) out.rx = String(Math.max(0, number(radius, 'radius')));
    return out;
  }
  function add(tag, own, style, words) {
    if (parts.length >= 3000) throw new Error('too many shapes; use fewer than 3000');
    const all = Object.assign({}, style);
    for (const key in own) all[key] = String(own[key]);
    parts.push({ tag, style: all, words: words || '', matrix: matrix.slice() });
  }
  /// Where a line from the middle of `from` toward `to` leaves it, with a little room.
  function edge(from, to) {
    const dx = to.centerX - from.centerX, dy = to.centerY - from.centerY, length = Math.hypot(dx, dy) || 1;
    const reach = Math.min(dx ? from.width / 2 / Math.abs(dx) : Infinity, dy ? from.height / 2 / Math.abs(dy) : Infinity, 1);
    return [from.centerX + dx * reach + dx / length * 6, from.centerY + dy * reach + dy / length * 6];
  }
  function ends(tool, a) {
    if (isArea(a[0]) && isArea(a[1])) return [...edge(a[0], a[1]), ...edge(a[1], a[0]), a[2]];
    if (Array.isArray(a[0]) && Array.isArray(a[1])) a = [...a[0].slice(0, 2), ...a[1].slice(0, 2), a[2]];
    return [...numbers(tool, ['x1', 'y1', 'x2', 'y2'], a), a[4]];
  }

  G.screen = area(0, 0, input.screen[0], input.screen[1]);
  G.elements = Object.keys(input.elements).map(id => (G[id] = area(...input.elements[id], true)));
  G.canvas = function (w, h, colour) {
    if (canvasSize) return area(0, 0, canvasSize[0], canvasSize[1]);
    if (parts.length) throw new Error('canvas: call it before drawing anything');
    canvasSize = [Math.min(4000, Math.max(100, number(w === undefined ? 1000 : w, 'canvas: width'))), Math.min(4000, Math.max(100, number(h === undefined ? 600 : h, 'canvas: height')))];
    if (typeof colour === 'string') G.rect(0, 0, canvasSize[0], canvasSize[1], { fill: colour });
    return area(0, 0, canvasSize[0], canvasSize[1]);
  };
  /// A place in the model's picture, as an area in real points.
  G.seen = function (x, y, x2, y2) {
    if (input.picture.length !== 2) throw new Error('seen: there is no picture');
    const [a, b] = numbers('seen', ['x', 'y'], [x, y]), sx = input.screen[0] / input.picture[0], sy = input.screen[1] / input.picture[1];
    const raw = [x, y, x2 === undefined ? x : x2, y2 === undefined ? y : y2].map(Number);
    numbers('seen', ['x2', 'y2'], raw.slice(2));
    if (raw.some((v, i) => v < 0 || v > input.picture[i % 2])) throw new Error('seen: that is outside the picture, which goes up to ' + input.picture.join(','));
    return area(Math.min(raw[0], raw[2]) * sx, Math.min(raw[1], raw[3]) * sy, Math.abs(raw[2] - raw[0]) * sx, Math.abs(raw[3] - raw[1]) * sy, true);
  };

  G.rect = function (...a) {
    if (isArea(a[0])) { const t = a[0], pad = t.isThing ? 6 : 0; a = [t.left - pad, t.top - pad, t.width + pad * 2, t.height + pad * 2, a[1] || (t.isThing ? { radius: 8 } : undefined)]; }
    let [x, y, width, height] = numbers('rect', ['x', 'y', 'width', 'height'], a);
    if (width < 0) { x += width; width = -width; }
    if (height < 0) { y += height; height = -height; }
    if (typeof a[4] === 'number') a[4] = Object.assign({}, a[5], { radius: a[4] });
    const style = look(a[4], false);
    if (style.rx) style.rx = String(Math.min(Number(style.rx), width / 2, height / 2));
    add('rect', { x, y, width, height }, style);
  };
  G.box = G.rect;
  G.ellipse = function (...a) {
    if (isArea(a[0])) { const t = a[0]; a = [t.centerX, t.centerY, t.width / 2 + 11, t.height / 2 + 9, a[1]]; }
    const [cx, cy, rx, ry] = numbers('ellipse', ['centre x', 'centre y', 'x radius', 'y radius'], a);
    add('ellipse', { cx, cy, rx: Math.abs(rx), ry: Math.abs(ry) }, look(a[4], false));
  };
  G.circle = function (...a) {
    if (isArea(a[0])) return G.ellipse(a[0], a[1]);
    const [cx, cy, r] = numbers('circle', ['centre x', 'centre y', 'radius'], a);
    add('circle', { cx, cy, r: Math.abs(r) }, look(a[3], false));
  };
  G.line = function (...a) {
    const [x1, y1, x2, y2, style] = ends('line', a);
    add('line', { x1, y1, x2, y2 }, look(style, true));
  };
  G.arrow = function (...a) {
    const [x1, y1, x2, y2, style] = ends('arrow', a), own = look(style, true);
    const angle = Math.atan2(y2 - y1, x2 - x1), size = Math.min(Math.max(12, Number(own['stroke-width']) * 4), Math.hypot(x2 - x1, y2 - y1) * 0.6);
    const wing = turn => [x2 - size * Math.cos(angle + turn), y2 - size * Math.sin(angle + turn)].map(v => Math.round(v * 100) / 100).join(',');
    add('line', { x1, y1, x2, y2 }, own);
    add('polyline', { points: wing(0.5) + ' ' + x2 + ',' + y2 + ' ' + wing(-0.5) }, Object.assign({}, own, { fill: 'none' }));
  };
  G.polygon = function (list, style) { add('polygon', { points: points('polygon', list).map(p => p.join(',')).join(' ') }, look(style, false)); };
  G.polyline = function (list, style) { add('polyline', { points: points('polyline', list).map(p => p.join(',')).join(' ') }, look(style, true)); };
  /// Smooth, and exactly through every point.
  G.curve = function (list, style) {
    const p = points('curve', list), isLoop = p.length > 3 && p[0].join() === p[p.length - 1].join();
    const near = i => isLoop ? p[(i + p.length - 1) % (p.length - 1)] : p[Math.min(p.length - 1, Math.max(0, i))];
    let d = 'M' + p[0].join(' ');
    for (let i = 0; i < p.length - 1; i++) {
      const [a, b, c, e] = [near(i - 1), p[i], p[i + 1], near(i + 2)];
      d += ' C' + [b[0] + (c[0] - a[0]) / 6, b[1] + (c[1] - a[1]) / 6, c[0] - (e[0] - b[0]) / 6, c[1] - (e[1] - b[1]) / 6, c[0], c[1]].map(v => Math.round(v * 100) / 100).join(' ');
    }
    add('path', { d }, look(style, true));
  };
  G.path = function (d, style) {
    if (typeof d !== 'string') throw new Error('path: needs text such as "M0 0 L10 10"');
    const isOpen = style === undefined || (typeof style === 'object' && style !== null && style.fill === undefined && !/z\s*$/i.test(d));
    add('path', { d }, look(style, isOpen));
  };
  G.text = function (words, x, y, style) {
    if (typeof words === 'number' && typeof y === 'string') [words, x, y] = [y, words, x];
    const [px, py] = numbers('text', ['x', 'y'], [x, y]), s = typeof style === 'string' ? { fill: style } : (style || {});
    const size = number(s.size || s.fontSize || s['font-size'] || 24, 'text: size'), align = s.align || s.anchor || 'center';
    const own = look({ fill: s.fill || s.color || (canvasSize ? 'white' : 'orange'), opacity: s.opacity }, false);
    add('text', { x: px, y: py, 'font-size': size, 'text-anchor': /left|start/.test(align) ? 'start' : /right|end/.test(align) ? 'end' : 'middle', 'dominant-baseline': 'middle' }, own, String(words).slice(0, 200));
  };
  /// Moves, turns and scales everything drawn inside.
  G.at = function (x, y, ...rest) {
    const draw = rest.find(v => typeof v === 'function'), how = rest.find(v => v && typeof v === 'object') || {};
    if (!draw) throw new Error('at: needs a function, such as at(100, 50, () => { ... })');
    const [tx, ty] = numbers('at', ['x', 'y'], [x, y]), turn = number(how.rotate || 0, 'at: rotate') * Math.PI / 180;
    const scale = how.scale === undefined ? 1 : number(how.scale, 'at: scale'), sx = scale * (how.flip ? -1 : 1);
    const old = matrix, oldShade = shade, [a, b, c, d, e, f] = old;
    const n = [Math.cos(turn) * sx, Math.sin(turn) * sx, -Math.sin(turn) * scale, Math.cos(turn) * scale];
    matrix = [a * n[0] + c * n[1], b * n[0] + d * n[1], a * n[2] + c * n[3], b * n[2] + d * n[3], a * tx + c * ty + e, b * tx + d * ty + f];
    if (how.opacity !== undefined) shade *= number(how.opacity, 'at: opacity');
    try { draw(); } finally { matrix = old; shade = oldShade; }
  };
  G.console = { log() {}, warn() {}, error() {} };
  G.__result = () => JSON.stringify(canvasSize ? { parts, canvas: canvasSize } : { parts });
})(globalThis);
