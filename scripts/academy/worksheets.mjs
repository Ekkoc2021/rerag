import { readFileSync, existsSync } from "node:fs";
import { join } from "node:path";
import { createHash } from "node:crypto";
import { backendDrill } from "./backend-drills.mjs";
import { root } from "./runtime.mjs";

export const dir = join(root, ".m2", "academy");
const text = (path) => readFileSync(path, "utf8").replaceAll("\r", "");
export function exercise(id) {
  if (/^(2[1-9]|3[0-8])$/.test(id)) return backendDrill(id);
  if (!/^(0[1-9]|1[0-9]|20)$/.test(id)) throw Error("请指定 01 至 38");
  if (id === "19" || id === "20") {
    const name = id === "20" ? "CircuitPolicy.java" : "Capstone.java";
    const solution = text(join(root, "scripts/academy", name));
    const starter = solution.replace(
      /(\/\/ TODO (\d)[^\n]*\n    static [^\n]+\{)\n[\s\S]*?\n    }/g,
      '$1\n        throw new UnsupportedOperationException("TODO $2");\n    }',
    );
    return { id, name, solution, starter };
  }
  const src = text(join(root, "docs/backend28/OperatorLab.java"));
  const start = src.indexOf("\n    // Lesson " + id) + 1;
  const end = src.indexOf("    // End " + id, start);
  const header =
    src.slice(0, src.indexOf("/**")) +
    "public class Practice" +
    id +
    " {\n" +
    src.slice(
      src.indexOf("\n    static void eq(") + 1,
      src.indexOf("\n    // Lesson 01") + 1,
    );
  const stub = src.indexOf(" {", src.indexOf("    static ", start)) + 2;
  const test = src.indexOf("    static void test" + id, start);
  if (!(start > 0 && stub > start && test > stub && end > test))
    throw Error("练习结构已变化 " + id);
  const footer =
    src.slice(test, end) +
    "    public static void main(String[] args) {\n        test" +
    id +
    '();\n        System.out.println("PASS ' +
    id +
    '");\n    }\n}\n';
  const starter =
    header +
    src.slice(start, stub) +
    '\n        throw new UnsupportedOperationException("TODO ' +
    id +
    '");\n    }\n\n' +
    footer;
  return {
    id,
    name: "Practice" + id + ".java",
    starter,
    solution: header + src.slice(start, test) + footer,
  };
}
export const ids = Array.from({ length: 38 }, (_, i) =>
  String(i + 1).padStart(2, "0"),
);
export function fingerprint(id) {
  const x = exercise(id);
  return createHash("sha256")
    .update(text(join(dir, x.name)))
    .update(x.starter)
    .digest("hex");
}
export function statuses() {
  return Object.fromEntries(
    ids.map((id) => {
      try {
        const stamp = join(dir, id + ".ok");
        if (!existsSync(join(dir, exercise(id).name))) return [id, "待创建"];
        return [
          id,
          existsSync(stamp) && text(stamp) === fingerprint(id)
            ? "已通过"
            : "待验证",
        ];
      } catch {
        return [id, "读取失败"];
      }
    }),
  );
}
