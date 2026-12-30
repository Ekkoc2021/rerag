import { createConnection } from "node:net";
import { host } from "./config.mjs";

// Check protocol replies. TCP connect alone also succeeds when the LAN ACL rejects the client.
function probe(port, request, matches) {
  return new Promise((resolve) => {
    const socket = createConnection({ host, port });
    function finish(ok) {
      socket.destroy();
      resolve(ok);
    }
    socket.setTimeout(2500, () => finish(false));
    socket.once("error", () => finish(false));
    socket.once("close", () => resolve(false));
    socket.once("connect", () => socket.write(request));
    socket.once("data", (reply) =>
      finish(matches.test(reply.toString("ascii"))),
    );
  });
}

async function http(port, path, accepted) {
  try {
    const response = await fetch("http://" + host + ":" + port + path, {
      redirect: "error",
      signal: AbortSignal.timeout(2500),
    });
    await response.body?.cancel();
    return accepted.includes(response.status);
  } catch {
    return false;
  }
}

export async function serviceChecks() {
  const services = [
    // PostgreSQL SSLRequest returns S or N before authentication.
    [
      "PostgreSQL · 开发库",
      probe(15441, Buffer.from("0000000804d2162f", "hex"), /^[SN]/),
    ],
    ["文档解析与 OCR", http(15442, "/health", [200])],
    ["Redis · 开发缓存", probe(15443, "PING\r\n", /^(-NOAUTH|\+PONG)/)],
    ["Elasticsearch · 开发索引", http(15444, "/", [401])],
  ];
  return Promise.all(
    services.map(async ([name, check]) => ({
      name,
      state: (await check) ? "可达" : "待检查",
    })),
  );
}
