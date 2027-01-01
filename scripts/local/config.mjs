// Reuse the lab profile, but isolate all mutable desktop data. Keep API keys in their original file.
import { existsSync, readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { randomBytes } from "node:crypto";
import { root } from "../academy/runtime.mjs";

export const home = join(root, ".m2", "local");
export const host = "192.168.1.8";
// Preserve this workstation's parser choice when regenerating the lab profile.
export const parserUrl = existsSync(join(home, "use-local-parser"))
  ? "http://127.0.0.1:18081"
  : "http://" + host + ":15442";
export const target = "ekko@" + host;
export const remoteOptions = [
  "-o",
  "ConnectTimeout=10",
  "-o",
  "StrictHostKeyChecking=yes",
];
if (existsSync(join(root, ".m2/rerag-lab-known-hosts"))) {
  remoteOptions.push("-o", "UserKnownHostsFile=.m2/rerag-lab-known-hosts");
}
const privateDir = join(home, "secrets");
const posix = (path) => path.replaceAll("\\", "/");
const token = () => randomBytes(32).toString("hex");

export function initialize() {
  mkdirSync(privateDir, { mode: 0o700, recursive: true });
  const keys = {};
  for (const [name, file] of Object.entries({
    pg: "lab.pg.password",
    es: "lab.es.password",
    parser: "lab.parser.token",
    cache: "lab.redis.password",
  })) {
    const path = join(privateDir, file);
    if (!existsSync(path))
      writeFileSync(path, token(), { flag: "wx", mode: 0o600 });
    keys[name] = readFileSync(path, "utf8").trim();
  }
  const users = join(home, "lab.users");
  if (!existsSync(users))
    writeFileSync(users, "learner=" + token() + "\ncurator=" + token() + "\n", {
      flag: "wx",
      mode: 0o600,
    });
  configure();
  return keys;
}
export function configure() {
  const model = resolve(
    process.env.RERAG_LOCAL_MODEL_CONFIG ||
      join(root, "../bitguild-deeprag-engine-main/config/stage4.yml"),
  );
  if (!existsSync(model))
    throw Error(
      "需要用 RERAG_LOCAL_MODEL_CONFIG 指定含 llm.apiKey、embedding.apiKey 的本地 YAML",
    );
  const users = join(home, "lab.users");
  if (!existsSync(users))
    throw Error("请先配置独立开发环境，见 deploy/local/README.md");
  let data = readFileSync(
    join(root, "deploy/lab/application-lab.yaml.example"),
    "utf8",
  ).replaceAll("\r", "");
  const pairs = [
    [
      '"configtree:/run/secrets/"',
      JSON.stringify([
        "file:" + posix(model),
        "configtree:" + posix(privateDir) + "/",
      ]),
    ],
    ["host: cache", "host: " + host + "\n      port: 15443"],
    ["pg-demo:5432/rerag_demo", host + ":15441/rerag_local"],
    ["username: rerag_demo", "username: rerag_dev"],
    ["${RERAG_CHAT_BASE_URL}", "https://api.deepseek.com/v1"],
    [
      "${RERAG_EMBEDDING_BASE_URL}",
      "https://dashscope.aliyuncs.com/compatible-mode/v1",
    ],
    ["${RERAG_LLM_CHAT_MODEL}", "deepseek-v4-flash"],
    ["${RERAG_LLM_EMBEDDING_MODEL}", "qwen3.7-text-embedding"],
    ["${RERAG_VECTOR_DIMENSIONS}", "1024"],
    ["${lab.chat.key}", "${llm.apiKey}"],
    ["${lab.embedding.key}", "${embedding.apiKey}"],
    ["${RERAG_DEMO_ES_URL}", "http://" + host + ":15444"],
    [
      "api-key: ${lab.es.key}",
      "username: rerag_desktop\n    password: ${lab.es.password}",
    ],
    ["rerag-demo-evidence-v1", "rerag-local-evidence-v1"],
    ["http://parser:8081", parserUrl],
    [
      "  milvus-url: http://vector:19530",
      "  live:\n    enabled: true\n    node: desktop",
    ],
    [
      "  identity:\n",
      "  identity:\n    bootstrap-file: " + JSON.stringify(posix(users)) + "\n",
    ],
  ];
  for (const [key, value] of pairs) {
    if (!data.includes(key))
      throw Error("请核对开发配置和试点模板，缺少 " + key);
    data = data.replaceAll(key, () => value);
  }
  if (existsSync(join(privateDir, "lab.telecom.key"))) {
    const dispatch = existsSync(join(privateDir, "lab.dispatch.key"))
      ? "    dispatch: http://" + host + ":15446\n" : "";
    const manuals = Array.from({length:60},(_,i)=>"main46-"+String(i+1).padStart(3,"0")+"@1").join(",");
    const existing = /multi-topic-versions: "([^"]*)"/;
    if (!existing.test(data)) throw Error("请核对多主题文档版本配置");
    data = data.replace(existing, (_,list) => 'multi-topic-versions: "' + list + ',' + manuals + ",line59-001@1,line59-002@1,line59-003@1" + '"');
    data = data.replace("rerag:\n", "rerag:\n  telecom:\n    url: http://" + host + ":15445\n" + dispatch);
  }
  const profile = join(home, "application-lab.yaml");
  writeFileSync(
    profile,
    "server:\n  address: 127.0.0.1\n  port: 18080\n" + data,
    { mode: 0o600 },
  );
  // Spring Boot reads ./config/ from the working directory, including an IDE main() launch.
  // Keep this local opt-in outside the JAR. Do not replace a developer's own settings.
  const defaults = join(root, "config", "application.properties");
  if (!existsSync(defaults)) {
    mkdirSync(join(root, "config"), { recursive: true });
    writeFileSync(
      defaults,
      [
        "# ReRAG local development. Only applies when launched from this checkout.",
        "spring.profiles.default=lab",
        "#---",
        "spring.config.activate.on-profile=lab",
        "spring.config.import=file:./.m2/local/application-lab.yaml",
        "",
      ].join("\n"),
      { flag: "wx" },
    );
  }
}

export function learnerToken() {
  return readFileSync(join(home, "lab.users"), "utf8").match(
    /^learner=([0-9a-f]{64})$/m,
  )?.[1];
}
