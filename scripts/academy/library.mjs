// Build the course from reviewed repository inputs. URLs never become filesystem paths.
import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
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

// Compared with 74a8d00. Replaced branches have new entry points in the current request path.
const moved = {
  "ReasoningGraph.routeAfterReflection · 212": 236,
  "ElasticsearchEvidenceIndex.embedAllForWrite · 467": 496,
  "ElasticsearchEvidenceIndex.embedAllForWrite · 494": 523,
  "ElasticsearchEvidenceIndex.vectorHits · 289": 318,
  "ElasticsearchEvidenceIndex.hydrate · 239": 264,
  "ElasticsearchEvidenceIndex.compare · 137": 157,
  "ElasticsearchEvidenceIndex.searchHybrid · 269": 294,
  "ElasticsearchEvidenceIndex.applyReranker · 329": 358,
  "ElasticsearchEvidenceIndex.validateReranked · 354": 383,
  "LlmQueryPlanner.plan · 79": 83,
  "LlmQueryPlanner.plan · 117": 127,
  "ExperimentPolicy.retrieve · 127": 156,
  "AnswerService.answerInConversation · 254": 255,
  "AnswerService.answerInConversation · 268": 269,
  "AnswerService.answerInConversation · 280": 281,
  "AnswerService.replayCompleted · 424": 426,
  "AnswerService.cacheable · 546": 548,
  "LabAccess.doFilterInternal · 93": 135,
  "ModelControl.call · 78": 85,
  "AnswerController.answer · 26": 29,
  "ManagedPipeline.answer · 162": 224,
  "LabAccess.doFilterInternal · 109": 157,
};
const revised = {
  "ManagedPipeline.answer · 162":
    "查看绑定的策略与后端，当前图执行已统一走 policy，留意精确路径提前返回。",
  "LabAccess.doFilterInternal · 109":
    "在 dispatch 检查分布式配额、流式与普通许可池，取消操作使用独立判断。",
  "ExperimentPolicy.retrieve · 127":
    "在 retrieveScoped 观察按授权空间查证，检查本次调用的剩余预算。",
};

function snippets(md) {
  const rows = [];
  // Only resolve source anchors in the curated breakpoint tables, never arbitrary Markdown links.
  for (const [, label, file, line, note] of md.matchAll(
    /^\| *\[([^\]]+)\]\(\.\.\/\.\.\/(rerag-(?:app\/[a-z-]+\/src\/main\/java|parser\/app)\/[\w/-]+\.(?:java|py))#L(\d+)\) *\| *(.+?) *\|/gm,
  )) {
    const lines = read(file).split("\n");
    const at = moved[label] || Number(line);
    const from = Math.max(1, at - 7);
    rows.push({
      label,
      file,
      at,
      from,
      note: revised[label] || note,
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

export function library() {
  const books = [];
  function add(kind, id, file) {
    const body = read("docs/" + file);
    const title = body.split("\n")[0].replace(/^#\s*(\d+\s*)?/, "");
    const anchors = kind === "source" ? snippets(body) : [];
    books.push({
      id: kind + id,
      kind,
      num: id,
      title,
      body,
      file: "docs/" + file,
      anchors,
    });
  }
  for (let n = 1; n <= 18; n++) {
    const id = id2(n);
    add("theory", id, "rag-lab/" + id + ".md");
    add("source", id, "backend28/" + id + ".md");
  }
  for (const file of readdirSync(join(root, "docs/learn")).sort()) {
    if (/^\d\d-.*\.md$/.test(file))
      add("story", file.slice(0, 2), "learn/" + file);
  }
  return {
    books,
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
