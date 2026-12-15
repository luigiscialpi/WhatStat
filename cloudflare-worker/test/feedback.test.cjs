const assert = require("node:assert/strict");
const { generateKeyPairSync } = require("node:crypto");
const fs = require("node:fs");
const Module = require("node:module");
const path = require("node:path");
const test = require("node:test");
const ts = require("typescript");

const sourcePath = path.join(__dirname, "../src/index.ts");
const source = fs.readFileSync(sourcePath, "utf8");
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText;
const workerModule = new Module(sourcePath, module);
workerModule.filename = sourcePath;
workerModule.paths = module.paths;
workerModule._compile(compiled, sourcePath);
const worker = workerModule.exports.default;

const { privateKey } = generateKeyPairSync("rsa", {
  modulusLength: 2048,
  privateKeyEncoding: { type: "pkcs8", format: "pem" },
  publicKeyEncoding: { type: "spki", format: "pem" },
});
const account = (project) => JSON.stringify({
  project_id: project,
  client_email: `${project}@example.test`,
  private_key: privateKey,
});
const env = {
  TELEGRAM_BOT_TOKEN: "test",
  FIREBASE_SERVICE_ACCOUNT_KEY: account("chatstat"),
  FIREBASE_SERVICE_ACCOUNT_KEY_LEGACY: account("whatstat"),
};

async function replyWithStatuses(statuses, oauthStatus = 200) {
  const telegram = [];
  const patches = [];
  const originalFetch = global.fetch;
  global.fetch = async (url, options = {}) => {
    if (url === "https://oauth2.googleapis.com/token") {
      return Response.json({ access_token: "test-token" }, { status: oauthStatus });
    }
    if (url.startsWith("https://firestore.googleapis.com/")) {
      const project = url.match(/projects\/([^/]+)/)[1];
      if (options.method === "PATCH") {
        patches.push(project);
        return Response.json({});
      }
      const status = statuses[project];
      return Response.json(status === 200 ? { fields: {} } : {}, { status });
    }
    if (url.startsWith("https://api.telegram.org/")) {
      telegram.push(JSON.parse(options.body).text);
      return Response.json({ ok: true });
    }
    throw new Error(`Unexpected URL: ${url}`);
  };
  try {
    const request = new Request("https://worker.test/webhook", {
      method: "POST",
      body: JSON.stringify({
        message: {
          text: "Risposta",
          message_id: 2,
          chat: { id: 1 },
          reply_to_message: { text: "#fb_123_456" },
        },
      }),
    });
    const response = await worker.fetch(request, env, {});
    assert.equal(response.status, 200);
    return { telegram, patches };
  } finally {
    global.fetch = originalFetch;
  }
}

test("replies in the project containing the feedback", async () => {
  const result = await replyWithStatuses({ chatstat: 404, whatstat: 200 });
  assert.deepEqual(result.patches, ["whatstat"]);
  assert.match(result.telegram[0], /Risposta registrata/);
});

test("continues searching if the first project is inaccessible", async () => {
  const result = await replyWithStatuses({ chatstat: 403, whatstat: 200 });
  assert.deepEqual(result.patches, ["whatstat"]);
});

test("reports Firestore errors instead of claiming the feedback is missing", async () => {
  const result = await replyWithStatuses({ chatstat: 403, whatstat: 404 });
  assert.deepEqual(result.patches, []);
  assert.match(result.telegram[0], /FIREBASE_SERVICE_ACCOUNT_KEY: Firestore chatstat: HTTP 403/);
});

test("reports missing feedback only when both projects return 404", async () => {
  const result = await replyWithStatuses({ chatstat: 404, whatstat: 404 });
  assert.match(result.telegram[0], /feedback non trovato nei progetti Firebase: chatstat, whatstat/);
});

test("reports OAuth errors", async () => {
  const result = await replyWithStatuses({}, 401);
  assert.match(result.telegram[0], /OAuth chatstat: HTTP 401/);
});
