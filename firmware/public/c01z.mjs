import * as m from "zigbee-herdsman-converters/lib/modernExtend";
import * as exposes from "zigbee-herdsman-converters/lib/exposes";

const cluster = "c01zDiagnostics";
const access = exposes.access;
const e = exposes.presets;
const settings = {
    night_minimum: {attribute: "minimum", command: "setMinimum", scale: 10},
    pwm_frequency: {attribute: "frequency", command: "setFrequency", scale: 1},
};
const settingsConverter = {
    key: Object.keys(settings),
    convertSet: async (ep, key, value) => {
        const {attribute, command, scale} = settings[key];
        const encoded = Number(value) * scale;
        const valid = key === "night_minimum" ? encoded >= 1 && encoded <= 100 : [500, 1000, 2000].includes(encoded);
        if (!valid || !Number.isInteger(encoded)) throw new Error("Unsupported C01Z setting");
        await ep.command(cluster, command, {value: encoded}, {disableDefaultResponse: false});
        const actual = await ep.read(cluster, [attribute]);
        return {state: {[key]: actual[attribute] / scale}};
    },
    convertGet: async (ep, key) => { await ep.read(cluster, [settings[key].attribute]); },
};

const parentPolicy = {
    key: ["coordinator_only"],
    convertSet: async (ep, key, value, meta) => {
        if (typeof value !== "boolean") throw new Error("coordinator_only expects true or false");
        await ep.command(cluster, "setParentPolicy", {value: Number(value)}, {disableDefaultResponse: false});
        if (value && ["0.6.1", "0.6.0", "0.5.4-ED", "0.5.4-QA", "0.5.5-QA"].includes(meta.device.softwareBuildID)) return;
        return {state: {[key]: value}};
    },
    convertGet: async (ep) => { await ep.read(cluster, ["coordinatorOnly"]); },
};
const parentAddress = {
    key: ["parent_address"],
    convertGet: async (ep) => { await ep.read(cluster, ["parentAddress"]); },
};

function decodeIncident(value) {
    const data = Buffer.from(value);
    if (!data.length) return "No recorded outage";
    if (data.length !== 23 || data[0] !== 1) return "Unknown incident format";
    const cause = ["", "probe refused locally", "probe timed out", "report submission failed", "APS delivery failed"][data[1]];
    const hex = n => "0x" + n.toString(16);
    const onOff = {0: "Off", 1: "On", 2: "Toggle", 64: "Off with effect", 65: "Recall scene", 66: "Timed On"};
    const level = ["Move to level", "Move", "Step", "Stop", "Move to level with On/Off", "Move with On/Off", "Step with On/Off", "Stop with On/Off"];
    const name = data[3] === 6 ? onOff[data[4]] : data[3] === 8 ? level[data[4]] : undefined;
    const command = data[3] ? `${name ?? hex(data[4])} (cluster ${hex(data[3])}, transaction ${data[5]})` : "none observed this boot";
    const reply = data.readUInt32LE(13);
    const attempt = data[22] === 255 ? "none" : hex(data[22]);
    return `${cause} (detail ${hex(data[2])}), uptime ${data.readUInt32LE(17)} ms; last command: ${command}; output ${data[6] ? "on" : "off"}, PWM ${data.readUInt16LE(7)}/${data.readUInt16LE(9)}; parent ${hex(data.readUInt16LE(11))}; last reply ${reply === 0xffffffff ? "unknown" : reply + " ms since boot"}; rejoin submission ${attempt}; ${data[21] ? "link recovered" : "recovery unconfirmed"}`;
}

function lightExtension(services) {
    const light = m.light({brightness: true, effect: false, powerOnBehavior: true, configureReporting: false,
        levelConfig: {features: ["current_level_startup"]}});
    if (!services) return light;
    light.toZigbee = light.toZigbee.map(converter => {
        if (!converter.key.includes("state") || !converter.key.includes("brightness")) return converter;
        return {...converter, convertSet: async (ep, key, value, meta) => {
            // A configured transition makes the standard converter send the cached level.
            // Keep a plain switch request intact so the strip can choose today's preset.
            const command = String(value).toLowerCase();
            if (key === "state" && ["on", "off", "toggle"].includes(command) &&
                meta.state.day_night_brightness === true && Object.keys(meta.message).length === 1 &&
                ep.getDevice) {
                await ep.command("genOnOff", command, {});
                const {onOff} = await ep.read("genOnOff", ["onOff"]);
                const {currentLevel} = await ep.read("genLevelCtrl", ["currentLevel"]);
                return {state: {state: onOff ? "ON" : "OFF", brightness: currentLevel}};
            }
            return converter.convertSet(ep, key, value, meta);
        }};
    });
    return light;
}

function definition(model, versions, policy = false) {
    const countdown = versions.includes("0.6.1");
    const services = countdown || versions.includes("0.6.0");
    const extraAttributes = policy ? {
        coordinatorOnly: {name: "coordinatorOnly", ID: 14, type: 0x10},
        parentAddress: {name: "parentAddress", ID: 15, type: 0x21},
    } : {};
    const extraCommands = policy ? {
        setParentPolicy: {name: "setParentPolicy", ID: 4, parameters: [{name: "value", type: 0x10}]},
    } : {};
    const clusterDefinition = {
        name: cluster, ID: 0xfc10,
        attributes: {
            ...extraAttributes,
            ...(countdown ? {remainingSeconds: {name: "remainingSeconds", ID: 19, type: 0x23}} : {}),
            ...(services ? {
                dailyBrightness: {name: "dailyBrightness", ID: 17, type: 0x10},
                incident: {name: "incident", ID: 18, type: 0x41},
            } : {}),
            ...((services || versions.some(v => v.endsWith("-QA"))) ? {parentTrialTrace: {name: "parentTrialTrace", ID: 16, type: 0x41}} : {}),
            timeline: {name: "timeline", ID: 11, type: 0x41},
            minimum: {name: "minimum", ID: 12, type: 0x20},
            frequency: {name: "frequency", ID: 13, type: 0x21},
        },
        commands: {
            ...extraCommands,
            ...(countdown ? {setCountdown: {name: "setCountdown", ID: 6, parameters: [{name: "seconds", type: 0x23}]}} : {}),
            ...(services ? {setDailyBrightness: {name: "setDailyBrightness", ID: 5, parameters: [{name: "value", type: 0x10}]}} : {}),
            setMinimum: {name: "setMinimum", ID: 2, parameters: [{name: "value", type: 0x20}]},
            setFrequency: {name: "setFrequency", ID: 3, parameters: [{name: "value", type: 0x21}]},
        },
        commandsResponse: {},
    };
    return {
        // Existing devices report this factory-independent model ID over the air.
        fingerprint: versions.map(softwareBuildID => ({modelID: "C01Z-Dev", manufacturerName: "Local", softwareBuildID})),
        model,
        vendor: "Local",
        description: "OpenC01Z single-channel dimmer",
        extend: [
            m.deviceAddCustomCluster(cluster, clusterDefinition),
            lightExtension(services),
        ],
        ota: true,
        exposes: [
            ...(countdown ? [e.numeric("countdown", access.ALL).withUnit("s").withValueMin(0).withValueMax(86400)
                .withValueStep(1).withDescription("Switch the strip to its opposite state after this many seconds. Zero cancels.")] : []),
            ...(services ? [
                e.binary("day_night_brightness", access.ALL, true, false).withDescription("Plain On uses 30% before 07:00 and 70% afterwards. Before time sync it uses 30%."),
                e.text("last_outage", access.STATE_GET).withDescription("Saved command, applied PWM and link outcome at the last incident"),
            ] : []),
            ...(policy ? [
                e.binary("coordinator_only", access.ALL, true, false)
                    .withDescription("Use the coordinator as the only parent. Requires direct radio coverage."),
                e.numeric("parent_address", access.STATE_GET)
                    .withDescription("Current Zigbee parent address (0 = coordinator, 1–65527 = router)"),
            ] : []),
            e.numeric("night_minimum", access.ALL).withUnit("%").withValueMin(0.1).withValueMax(10).withValueStep(0.1)
                .withDescription("PWM duty at the lowest nonzero brightness"),
            e.enum("pwm_frequency", access.ALL, [500, 1000, 2000]).withDescription("PWM frequency in Hz"),
            e.text("command_trace", access.STATE_GET).withDescription("Timed command, PWM, APS and network events (hex)"),
        ],
        fromZigbee: [{
            cluster, type: ["readResponse", "attributeReport"],
            convert: (model, msg) => {
                const state = {};
                if (countdown && msg.data.remainingSeconds !== undefined) state.countdown = msg.data.remainingSeconds;
                for (const [key, {attribute, scale}] of Object.entries(settings)) {
                    if (msg.data[attribute] !== undefined) state[key] = msg.data[attribute] / scale;
                }
                if (policy && msg.data.coordinatorOnly !== undefined)
                    state.coordinator_only = Boolean(msg.data.coordinatorOnly);
                if (policy && msg.data.parentAddress !== undefined)
                    state.parent_address = msg.data.parentAddress;
                if (services && msg.data.dailyBrightness !== undefined)
                    state.day_night_brightness = Boolean(msg.data.dailyBrightness);
                if (services && msg.data.incident !== undefined)
                    state.last_outage = decodeIncident(msg.data.incident);
                const trace = msg.data.timeline;
                if (trace !== undefined) state.command_trace = Buffer.from(trace).toString("hex");
                return state;
            },
        }],
        toZigbee: [settingsConverter, ...(countdown ? [{
            key: ["countdown"],
            convertSet: async (ep, key, seconds) => {
                if (!Number.isInteger(seconds) || seconds < 0 || seconds > 86400)
                    throw new Error("Countdown expects whole seconds from 0 to 86400");
                // After OTA, Zigbee2MQTT can still hold the previous build's cluster schema.
                ep.getDevice().addCustomCluster(cluster, clusterDefinition);
                await ep.command(cluster, "setCountdown", {seconds}, {disableDefaultResponse: false});
                const {remainingSeconds} = await ep.read(cluster, ["remainingSeconds"]);
                return {state: {countdown: remainingSeconds}};
            },
            convertGet: async ep => {
                ep.getDevice().addCustomCluster(cluster, clusterDefinition);
                await ep.read(cluster, ["remainingSeconds"]);
            },
        }] : []), ...(services ? [{
            key: ["day_night_brightness"],
            convertSet: async (ep, key, value) => {
                if (typeof value !== "boolean") throw new Error("Expected true or false");
                await ep.command(cluster, "setDailyBrightness", {value: Number(value)}, {disableDefaultResponse: false});
                const actual = await ep.read(cluster, ["dailyBrightness"]);
                return {state: {[key]: Boolean(actual.dailyBrightness)}};
            },
            convertGet: async ep => { await ep.read(cluster, ["dailyBrightness"]); },
        }, {
            key: ["last_outage"], convertGet: async ep => { await ep.read(cluster, ["incident"]); },
        }] : []), ...(policy ? [parentPolicy, parentAddress] : []), {
            key: ["command_trace"], convertGet: async (ep) => { await ep.read(cluster, ["timeline"]); },
        }],
        configure: async (device, coordinator) => {
            device.addCustomCluster(cluster, clusterDefinition);
            const ep = device.getEndpoint(1);
            for (const [name, attribute] of [["genOnOff", "onOff"], ["genLevelCtrl", "currentLevel"]]) {
                await ep.bind(name, coordinator);
                await ep.configureReporting(name, [{
                    attribute, minimumReportInterval: 1, maximumReportInterval: 120, reportableChange: 1,
                }]);
            }
            await ep.read(cluster, ["minimum", "frequency", ...Object.keys(extraAttributes), ...(services ? ["dailyBrightness", "incident"] : []),
                ...(countdown ? ["remainingSeconds"] : [])]);
        },
    };
}

export default [
    definition("OpenC01Z-0.5", ["0.5.0", "0.5.1", "0.5.3"]),
    definition("OpenC01Z-0.5.2-ED", ["0.5.2"], true),
    definition("OpenC01Z-0.5.3-ED", ["0.5.3-ED"], true),
    definition("OpenC01Z-0.5.4-ED", ["0.5.4-ED"], true),
    definition("OpenC01Z-0.5.4", ["0.5.4-QA"], true),
    definition("OpenC01Z-0.6.1", ["0.6.1"], true),
    definition("OpenC01Z-0.6.0", ["0.6.0"], true),
    definition("OpenC01Z-0.5.5", ["0.5.5-QA"], true),
];
