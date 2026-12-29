// SPDX-License-Identifier: GPL-3.0-or-later
// Run after applying the project's submodule patches with node --test tests/plugin/modgui.test.js
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const { runInNewContext } = require('node:vm');

const root = join(__dirname, '../..');
const read = path => readFileSync(join(root, path), 'utf8');

test('Guitarix Boxy templates select the stylesheet layout for their controls', () => {
    for (const name of ['gx_mxrdist', 'gx_w20', 'gxmetal_amp', 'gxmetal_head']) {
        const bundle = '3rd_party/guitarix/trunk/src/LV2/' + name + '.lv2/';
        const ttl = read(bundle + 'modgui.ttl');
        const html = read(bundle + ttl.match(/modgui:iconTemplate\s+<([^>]+)>/)[1]);
        const css = read(bundle + ttl.match(/modgui:stylesheet\s+<([^>]+)>/)[1]);
        const count = ttl.match(/lv2:symbol/g).length;
        const layout = { 2: 'mod-two-knobs', 4: 'mod-four-knobs' }[count];
        assert.ok(html.match(/class="([^"]+)"/)[1].split(/\s+/).includes(layout), name);
        assert.ok(css.includes('.' + layout + ' .mod-control-group .mod-knob .mod-knob-image'), name);
    }
});

test('Studio Preamp Bright knob follows saved state, taps and host refreshes', () => {
    let value = 1;
    const knob = {
        style: {},
        classList: { contains: cls => cls === 'mod-knob-image', toggle() {} },
        getAttribute: name => name === 'mod-port-symbol' ? 'bright_l' : null,
        closest: () => null,
        addEventListener(type, handler) { this[type] = handler; }
    };
    const window = {};
    runInNewContext(read('app/src/main/assets/modgui_runtime.js'), {
        $PORTS_JSON: [{ symbol: 'bright_l', min: 0, max: 1, toggle: true }],
        window,
        document: {
            addEventListener() {},
            querySelectorAll: selector => selector === '[mod-role="input-control-port"]' ? [knob] : []
        },
        AndroidHost: {
            getParameter: () => value,
            setParameter(symbol, next) { assert.equal(symbol, 'bright_l'); value = next; }
        }
    });
    assert.equal(knob.style.backgroundPosition, '100% center');
    knob.click({ preventDefault() {}, stopPropagation() {} });
    assert.equal(value, 0);
    assert.equal(knob.style.backgroundPosition, '0% center');
    value = 1;
    window._modRefreshPorts();
    assert.equal(knob.style.backgroundPosition, '100% center');
});

function renderFootswitch(ports, values) {
    const window = {};
    const writes = [];
    const makeElement = () => ({
        style: {},
        classList: {
            toggle(name, enabled) { this[name] = enabled; },
            add(name) { this[name] = true; }
        },
        setAttribute(name, value) { this[name] = value; },
        addEventListener(type, handler) { this[type] = handler; }
    });
    const pedal = makeElement();
    const light = makeElement();
    runInNewContext(read('app/src/main/assets/modgui_runtime.js'), {
        $PORTS_JSON: ports.map(p => ({ min: 0, max: 1, toggle: true, ...p })),
        window,
        document: {
            addEventListener() {},
            querySelectorAll(selector) {
                if (selector === '[mod-role="bypass"]') return [pedal];
                if (selector === '[mod-role="bypass-light"]') return [light];
                return [];
            }
        },
        AndroidHost: {
            getParameter: symbol => values[symbol],
            setParameter(symbol, next) { writes.push([symbol, next]); values[symbol] = next; }
        }
    });
    return { pedal, light, writes, refresh: window._modRefreshPorts };
}

test('power and LED follow the enabled port independently of later toggles', () => {
    for (const symbol of ['BYPASS', 'Bypass', 'Power_8', 'enabled']) {
        const values = { [symbol]: 1, HIGHGAIN: 0 };
        const { pedal, light, writes, refresh } = renderFootswitch([
            { symbol, toggle: symbol !== 'enabled' }, { symbol: 'HIGHGAIN' }
        ], values);
        assert.equal(light.classList.on, true);
        pedal.click();
        assert.deepEqual(writes, [[symbol, 0]]);
        assert.equal(light.classList.on, false);
        values[symbol] = 1;
        refresh();
        assert.equal(light.classList.on, true);
    }
});

test('pedals without a power port never switch unrelated controls or lights', () => {
    for (const symbols of [[], ['HIGHGAIN'], ['bright_l', 'bright_r']]) {
        const { pedal, light, writes, refresh } = renderFootswitch(
            symbols.map(symbol => ({ symbol })), { HIGHGAIN: 0, bright_l: 1, bright_r: 0 });
        assert.equal(pedal['aria-disabled'], 'true');
        assert.equal(pedal.click, undefined);
        refresh();
        assert.equal(light.classList.on, true);
        assert.deepEqual(writes, []);
    }
});

test('standalone NAM quality takes priority and keeps Lite and Full thresholds', () => {
    const { pedal, writes } = renderFootswitch([
        { symbol: 'quality_scale', toggle: false, namQuality: true }, { symbol: 'BYPASS' }
    ], { quality_scale: 0.5, BYPASS: 0 });
    assert.equal(pedal.classList['nam-quality'], true);
    pedal.click();
    pedal.click();
    assert.deepEqual(writes, [['quality_scale', 0.25], ['quality_scale', 1]]);
});
