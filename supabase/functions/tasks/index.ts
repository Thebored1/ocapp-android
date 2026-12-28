// Scheduled tasks: runs the ones that are due, for every user. Called every 15 minutes by pg_cron
// (see the tasks_schedule migration) with the x-cron-secret header. The agent itself is the apps'
// shared Kotlin core compiled to WebAssembly (runner.mjs + wasm.ts, built by scripts/build-tasks.mjs).
import * as joda from "npm:@js-joda/core@3.2.0";
import { DOMParser, parseHTML } from "npm:linkedom@0.18.5";
import { WASM_B64 } from "./wasm.ts";

// web_fetch reads pages with the browser's DOM (DOMParser, Node, Element…), which the edge runtime doesn't have.
const dom = parseHTML("<!doctype html><html><body></body></html>") as any;
const g = globalThis as any;
g.DOMParser ??= DOMParser;
for (const name of ["Node", "Element", "HTMLElement", "Text", "Document", "DocumentFragment", "Comment"]) g[name] ??= dom[name];
(globalThis as any).__ocappWasm = Uint8Array.from(atob(WASM_B64), (c) => c.charCodeAt(0));
const { instantiate } = await import("./runner.mjs");
const { exports } = await instantiate({ "@js-joda/core": joda });

Deno.serve((req) => {
  const secret = Deno.env.get("TASKS_SECRET");
  if (!secret || req.headers.get("x-cron-secret") !== secret) return new Response("forbidden", { status: 403 });
  // Answer at once and keep working in the background (up to the runtime's time limit).
  const work = (async () => {
    try {
      const report = await exports.runDueTasks(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, 2);
      console.log(String(report));
    } catch (e) {
      console.error("tasks failed", e);
    }
  })();
  (globalThis as any).EdgeRuntime?.waitUntil?.(work);
  return new Response("started");
});
