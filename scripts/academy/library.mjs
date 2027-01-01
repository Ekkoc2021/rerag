// Build the course from reviewed repository inputs. URLs never become filesystem paths.
import { readFileSync, readdirSync } from "node:fs";
import { join, posix } from "node:path";
import { walk } from "./walk.mjs";
import { root } from "./runtime.mjs";
import { exercise, ids } from "./worksheets.mjs";

const read = (name) =>
  readFileSync(join(root, name), "utf8").replaceAll("\r", "");
const id2 = (n) => String(n).padStart(2, "0");

function questions() {
  const result = [];
  for (let i = 1; i <= 6; i++) {
    const book = read("docs/interview29/" + i + ".md");
    for (const part of book.split(/^## /m).slice(1)) {
      const group = part.split("\n")[0];
      const source = part.match(/backend28\/(\d\d)\.md/)?.[1];
      const incident = part.split("### F")[1]?.trim();
      for (const item of part
        .split(/^### /m)
        .filter((s) => s.startsWith("Q"))) {
        const match = item
          .trim()
          .match(
            /^(Q\d{3})\s+([^\n]+)\n+([\s\S]+?)\n+\*\*追问\s*([^*]+)\*\*\s*([\s\S]+)$/,
          );
        if (!match) throw Error("面试题格式异常 " + item.slice(0, 10));
        const [, id, title, answer, follow, reference] = match;
        result.push({
          id,
          title,
          answer,
          follow,
          reference,
          source,
          group,
          incident,
        });
      }
    }
  }
  if (result.length !== 150 || new Set(result.map((x) => x.id)).size !== 150)
    throw Error("题库不完整");
  return result;
}

function snippets(md) {
  const rows = [];
  // Only resolve source anchors in the curated breakpoint tables, never arbitrary Markdown links.
  for (const [, label, file, line, note] of md.matchAll(
    /^\| *\[([^\]]+)\]\(\.\.\/\.\.\/(rerag-(?:app\/[a-z-]+\/src\/main\/java|parser\/app)\/[\w/-]+\.(?:java|py))#L(\d+)\) *\| *(.+?) *\|/gm,
  )) {
    const lines = read(file).split("\n");
    const at = Number(line);
    const from = Math.max(1, at - 7);
    rows.push({
      label,
      file,
      at,
      from,
      note,
      lines: lines.slice(from - 1, at + 14),
    });
  }
  return rows;
}

function telecom() {
  const probes = read("evaluation/source28/reports/source28-primary.jsonl")
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
  const cases = JSON.parse(read("evaluation/telecom/frozen.json")).cases;
  const reports = read("evaluation/telecom/reports/telecom27-formal.jsonl")
    .trim()
    .split("\n")
    .map((s) => JSON.parse(s));
  return cases.map(({ id, actor, request, terms, evidence, refuse }) => {
    const { answer, citations, ms, reason, cached, status } = reports.find(
      (row) => row.id === id,
    );
    return {
      id,
      actor,
      request,
      terms,
      rank: probes.find(
        (row) => row.kind === "rank" && row.id === id && row.actor === actor,
      ),
      evidence,
      refuse,
      answer,
      citations,
      ms,
      reason,
      cached,
      status,
    };
  });
}

// Only course-owned examples are served. Browser-supplied paths are never read.
const allowed = new Set([
  'docs/rag-lab/TinyRag.java', 'deploy/local/README.md', 'deploy/scale/kafka-lab.sh',
  'rerag-app/rerag-boot/src/main/resources/static/live.js','rerag-admin/src/components/Upload.vue',
  'rerag-app/rerag-boot/pom.xml','scripts/academy/KafkaLab.java','scripts/scale/gateway.mjs',
  'evaluation/scale/62/functional.json','evaluation/scale/65/functional.json',
  'evaluation/scale/69/failover.json','docs/learn/66-Kafka与文档任务可靠交接.md',
  'docs/learn/70-本机集群与故障复验.md','rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/HotAnswerWindow.java'
])
function resources(body) {
  const items = []
  for (const [,label,href] of body.matchAll(/\[([^\]]+)\]\(([^)]+)\)/g)) {
    if (/^https:\/\/(kafka|rocketmq)\.apache\.org\//.test(href)) items.push({label,href})
    else {
      const file=posix.join('docs/stack70',href.split('#')[0])
      if (allowed.has(file)) items.push({label,file,text:read(file)})
    }
  }
  return items
}

export function library() {
  const books = [];
  function add(kind, id, file) {
    const body = read("docs/" + file);
    const title = body.split("\n")[0].replace(/^#\s*(\d+\s*)?/, "");
    const anchors = kind === "source" || kind === "stack" ? snippets(body) : [];
    books.push({
      id: kind + id,
      kind,
      num: id,
      title,
      body,
      file: "docs/" + file,
      resources: kind === "stack" ? resources(body) : [],
      anchors,
    });
  }
  for (let n = 1; n <= 18; n++) {
    const id = id2(n);
    add("theory", id, "rag-lab/" + id + ".md");
    add("source", id, "backend28/" + id + ".md");
    add("stack", id, "stack70/" + id + ".md");
  }
  for (const file of readdirSync(join(root, "docs/learn")).sort()) {
    if (/^\d\d-.*\.md$/.test(file))
      add("story", file.slice(0, 2), "learn/" + file);
  }
  return {
    books,
    kafkaCourse: read("scripts/field78/KafkaCourse.java"),
    kafkaRuns: JSON.parse(read("evaluation/field78/kafka.json")).rows,
    field: readdirSync(join(root, "docs/field78")).sort()
      .filter(name => /^7[1-8](-[0-9]{2})?\.md$/.test(name))
      .map(name => {
        const body=read("docs/field78/"+name)
        return {id:name.slice(0,-3), title:body.split("\n")[0].replace(/^# /,""),body}
      }),
    walk: walk(read),
    questions: questions(),
    cases: telecom(),
    exercises: ids.map(exercise),
  };
}
export function diagrams() {
  const images = new Map();
  for (const [svg, id] of read("docs/rag-lab/atlas.html").matchAll(
    /<svg id="fig(\d{3})"[\s\S]*?<\/svg>/g,
  )) {
    images.set("/learn/fig" + id + ".svg", svg);
  }
  if (images.size !== 36) throw Error("原理图数量异常");
  return images;
}
