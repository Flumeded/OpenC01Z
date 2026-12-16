// Pass a copy of the converter next to the zigbee-herdsman-converters installation under test.
import assert from "node:assert/strict";
import {createRequire} from "node:module";
import {resolve} from "node:path";
import {pathToFileURL} from "node:url";

const url = process.argv[2] ? pathToFileURL(resolve(process.argv[2])) : new URL("../public/c01z.mjs", import.meta.url);
const {prepareDefinition} = createRequire(url)("zigbee-herdsman-converters");
const {default: definitions} = await import(url);
for (const source of definitions) {
    const definition = prepareDefinition(source);
    assert.match(definition.model, /^OpenC01Z-/);
    assert.ok(source.fingerprint.length > 0);
    for (const id of source.fingerprint) {
        assert.equal(id.modelID, "C01Z-Dev");
        assert.equal(id.manufacturerName, "Local");
    }
    const current = source.fingerprint.some(id => ["0.6.0","0.6.1"].includes(id.softwareBuildID));
    assert.equal(definition.exposes.some(e => e.property === "day_night_brightness"), current);
    const countdown = source.fingerprint.some(id => id.softwareBuildID === "0.6.1");
    assert.equal(definition.exposes.some(e => e.property === "countdown"), countdown);
    const startupReads = [];
    const configEndpoint = {bind: async () => {}, configureReporting: async () => {},
        read: async (cluster, attributes) => startupReads.push(...attributes)};
    await source.configure({addCustomCluster() {}, getEndpoint: () => configEndpoint}, {});
    assert.equal(startupReads.includes("remainingSeconds"), countdown);
    if (!current) continue;
    const setting = definition.toZigbee.find(c => c.key.includes("day_night_brightness"));
    const reader = definition.fromZigbee.find(c => c.cluster === "c01zDiagnostics");
    const calls = [];
    const ep = {command: async (...args) => calls.push(args), read: async () => ({dailyBrightness: 1})};
    assert.deepEqual(await setting.convertSet(ep, "day_night_brightness", true), {state: {day_night_brightness: true}});
    assert.equal(calls[0][1], "setDailyBrightness");
    const light = definition.toZigbee.find(c => c.key.includes("state") && c.key.includes("brightness"));
    const lamp = Object.assign(new class Endpoint {}(), {ID: 1, deviceIeeeAddress: "unit-test", meta: {onLevelSupported: false}, save() {}, getDevice: () => ({}), command: async (...args) => calls.push(args),
        read: async cluster => cluster === "genOnOff" ? {onOff: 1} : {currentLevel: 178}});
    for (const state of ["ON", "TOGGLE"]) {
        const meta = {message: {state}, state: {day_night_brightness: true, brightness: 254}, options: {transition: 0.7}};
        assert.deepEqual(await light.convertSet(lamp, "state", state, meta), {state: {state: "ON", brightness: 178}});
        assert.deepEqual(calls.at(-1), ["genOnOff", state.toLowerCase(), {}]);
    }
    for (const state of ["ON", "TOGGLE"]) {
        const meta = {mapped: definition, message: {state}, state: {state: "OFF", day_night_brightness: false, brightness: 111}, options: {transition: 0.7}};
        await light.convertSet(lamp, "state", state, meta);
        assert.equal(calls.at(-1)[0], "genLevelCtrl");
        assert.equal(calls.at(-1)[2].level, 111);
        assert.equal(calls.at(-1)[2].transtime, 7);
    }
    if (countdown) {
        const timer = definition.toZigbee.find(c => c.key.includes("countdown"));
        let schema;
        const device = {addCustomCluster(name, next) { assert.equal(name, "c01zDiagnostics"); schema = next; }};
        const endpoint = {
            getDevice: () => device,
            command: async (...args) => { assert.equal(schema.commands.setCountdown.ID, 6); calls.push(args); },
            read: async () => { assert.equal(schema.attributes.remainingSeconds.ID, 19); return {remainingSeconds: 42}; },
        };
        await timer.convertGet(endpoint, "countdown");
        schema = undefined;
        assert.deepEqual(await timer.convertSet(endpoint, "countdown", 42), {state: {countdown: 42}});
        assert.deepEqual(calls.at(-1).slice(0,3), ["c01zDiagnostics","setCountdown",{seconds:42}]);
        assert.equal(reader.convert({}, {data: {remainingSeconds: 0}}).countdown, 0);
        await assert.rejects(timer.convertSet(endpoint, "countdown", 86401));
    }
    const outage = data => reader.convert({}, {data: {incident: data}}).last_outage;
    assert.equal(outage(Buffer.alloc(0)), "No recorded outage");
    const record = Buffer.alloc(23);
    record.set([1, 4, 0xe9, 6, 0, 42, 0]);
    record.writeUInt16LE(48000, 9);
    record.writeUInt16LE(0x1234, 11);
    record.writeUInt32LE(12345, 13);
    record.writeUInt32LE(22345, 17);
    record[21] = 1;
    for (const field of ["APS delivery failed", "Off (cluster", "transaction 42", "0x1234", "12345 ms", "link recovered"])
        assert(outage(record).includes(field));
}
assert(definitions.some(d => d.fingerprint.some(id => ["0.6.0","0.6.1"].includes(id.softwareBuildID))));
console.log("Verified version fingerprints, countdown encoding, both day/night settings, 700 ms transition and incident decoding.");
