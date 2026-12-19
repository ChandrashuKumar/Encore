#!/usr/bin/env node
// The reference client: behaves as a video player that follows the client contract (FR-2).
//
//   node client/player.js --base http://localhost:8081 --video vid-1 --viewer u-1 \
//        --script "watch:30,rewind:20,watch:10,skip:300,watch:10" [--speed 10] [--retry-every 2]
//
// Actions in --script, run in order:
//   watch:N   play N seconds of video, sending a ping each time 10 more seconds have been played
//   skip:P    jump forward to position P, and ping there at once
//   rewind:P  jump back to position P, and ping there at once
//   pause:N   wait N real seconds and send nothing
//
// --speed N plays N video seconds per real second. Pings stay 10 video seconds apart at any speed.
// --retry-every N sends every Nth ping a second time, with the same session and sequence (T-8).
//
// Needs Node 18 or newer (for the built-in fetch). Exits with code 1 if any ping was not accepted.

'use strict';

const { randomUUID } = require('node:crypto');

const PING_INTERVAL = 10;   // video seconds between pings (FR-2, D-005)
const MAX_ATTEMPTS = 5;     // tries per ping when the server answers 429 or 503

function parseArgs(argv) {
    const args = { speed: 1, retryEvery: 0 };
    for (let i = 0; i < argv.length; i += 2) {
        const name = argv[i];
        const value = argv[i + 1];
        if (value === undefined) throw new Error(`missing value for ${name}`);
        switch (name) {
            case '--base': args.base = value.replace(/\/$/, ''); break;
            case '--video': args.video = value; break;
            case '--viewer': args.viewer = value; break;
            case '--script': args.script = value; break;
            case '--speed': args.speed = Number(value); break;
            case '--retry-every': args.retryEvery = Number(value); break;
            default: throw new Error(`unknown option ${name}`);
        }
    }
    for (const required of ['base', 'video', 'viewer', 'script']) {
        if (!args[required]) throw new Error(`--${required} is required`);
    }
    if (!(args.speed > 0)) throw new Error('--speed must be a positive number');
    return args;
}

function parseScript(script) {
    return script.split(',').map((part) => {
        const [action, raw] = part.trim().split(':');
        const value = Number(raw);
        if (!['watch', 'skip', 'rewind', 'pause'].includes(action) || !Number.isInteger(value) || value < 0) {
            throw new Error(`bad script step "${part}"`);
        }
        return { action, value };
    });
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

class Player {
    constructor(args) {
        this.args = args;
        this.sessionId = randomUUID();   // new for every playback session (FR-2 rule 2, D-029)
        this.sequence = 0;
        this.position = 0;
        this.sinceLastPing = 0;
        this.failed = 0;
    }

    async run(steps) {
        console.log(`session ${this.sessionId}, video ${this.args.video}, viewer ${this.args.viewer}`);
        for (const { action, value } of steps) {
            if (action === 'watch') await this.watch(value);
            else if (action === 'pause') await sleep(value * 1000);
            else await this.jump(action, value);
        }
        console.log(`done: ${this.sequence} pings, ${this.failed} not accepted`);
        return this.failed === 0;
    }

    async watch(seconds) {
        const msPerSecond = 1000 / this.args.speed;
        for (let i = 0; i < seconds; i++) {
            await sleep(msPerSecond);
            this.position++;
            this.sinceLastPing++;
            if (this.sinceLastPing === PING_INTERVAL) {
                this.sinceLastPing = 0;
                await this.ping(`watch`);
            }
        }
    }

    // A jump pings at the new position at once, so the server learns where the viewer went
    // before the next 10 seconds are played (the rewind and skip pings of the FR-3 example).
    async jump(action, position) {
        this.position = position;
        this.sinceLastPing = 0;
        await this.ping(action);
    }

    async ping(reason) {
        this.sequence++;
        const body = JSON.stringify({
            viewerId: this.args.viewer,
            sessionId: this.sessionId,
            videoId: this.args.video,
            position: this.position,
            sequence: this.sequence,
            clientTs: Date.now(),
        });
        await this.send(body, `#${this.sequence} pos ${this.position} (${reason})`);
        if (this.args.retryEvery > 0 && this.sequence % this.args.retryEvery === 0) {
            // A retry carries the same session and sequence as the original (FR-2 rule 2).
            await this.send(body, `#${this.sequence} pos ${this.position} (retry)`);
        }
    }

    async send(body, label) {
        for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            let status;
            let retryAfter = 1;
            try {
                const response = await fetch(`${this.args.base}/v1/pings`, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body,
                });
                status = response.status;
                retryAfter = Number(response.headers.get('retry-after')) || 1;
                await response.arrayBuffer();
            } catch (error) {
                status = `network error: ${error.cause?.code ?? error.message}`;
            }
            console.log(`ping ${label} -> ${status}`);
            if (status === 202) return;
            if (status !== 429 && status !== 503 && typeof status === 'number') break;
            if (attempt < MAX_ATTEMPTS) await sleep(retryAfter * 1000);
        }
        this.failed++;
    }
}

async function main() {
    let args;
    let steps;
    try {
        args = parseArgs(process.argv.slice(2));
        steps = parseScript(args.script);
    } catch (error) {
        console.error(`player: ${error.message}`);
        process.exit(2);
    }
    const ok = await new Player(args).run(steps);
    process.exit(ok ? 0 : 1);
}

main();
