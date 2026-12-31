"""Render and check the manifests without connecting to any Kubernetes cluster."""
import argparse
import copy
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

import kubernetes_validate
import yaml

ROOT = Path(__file__).resolve().parent


def command(*args):
    return subprocess.check_output(args, text=True, encoding="utf-8")


def check(condition, what):
    if not condition:
        raise ValueError(what)


def roles(index):
    for role in ("api", "worker"):
        name = "rerag-" + role
        deploy = index["Deployment", name]
        spec = deploy["spec"]
        template = spec["template"]
        labels = template["metadata"]["labels"]
        pod = template["spec"]
        container, = pod["containers"]
        env = {item["name"]: item for item in container["env"]}
        check(env["RERAG_ROLE"]["value"] == role, "role mismatch")
        check(env["RERAG_QUALITY_WORKERS"]["value"] == str(role == "worker").lower(), "mixed workers")
        check(env["RERAG_LIVE_NODE"]["valueFrom"]["fieldRef"]["fieldPath"] == "metadata.name"
              and len(name) + 17 <= 32, "invalid lease node")
        check(env["SERVER_ADDRESS"]["value"] == "0.0.0.0", "pod IP not reachable")
        check(env["SPRING_PROFILES_ACTIVE"]["value"] == "lab", "wrong profile")
        check(env["RERAG_LIVE_ENABLED"]["value"] == "true", "missing live profile")
        check(pod["automountServiceAccountToken"] is False, "unexpected API token")
        check(spec["strategy"]["rollingUpdate"]["maxUnavailable"] == 0, "unsafe rolling update")
        check(container["securityContext"]["readOnlyRootFilesystem"] is True, "mutable image")
        check(container["readinessProbe"]["httpGet"]["path"] == "/actuator/health", "wrong readiness")
        check("tcpSocket" in container["livenessProbe"] and "startupProbe" in container, "missing probes")
        check("cpu" in container["resources"]["requests"], "CPU HPA cannot calculate utilization")
        service = index["Service", name]["spec"]
        budget = index["PodDisruptionBudget", name]["spec"]
        policy = index["NetworkPolicy", "ingress-" + role]["spec"]
        check(labels == service["selector"] == budget["selector"]["matchLabels"]
              == policy["podSelector"]["matchLabels"] == spec["selector"]["matchLabels"], "selector mismatch")
        peers = policy["ingress"][0]["from"]
        clients = {item["podSelector"]["matchLabels"]["app.kubernetes.io/name"] for item in peers}
        check(clients == ({"rerag-prometheus"} if role == "worker" else {"rerag-prometheus", "rerag-gateway"}),
              "unexpected traffic to " + role)
        hpa = index["HorizontalPodAutoscaler", name]["spec"]
        check(hpa["scaleTargetRef"]["name"] == name and
              budget["minAvailable"] < hpa["minReplicas"] <= spec["replicas"] <= hpa["maxReplicas"],
              "HPA/PDB conflict")


def monitoring(index, promtool):
    configs = {}
    for role in ("grafana", "prometheus"):
        pod = index["StatefulSet", "rerag-" + role]["spec"]["template"]["spec"]
        for mount in pod["volumes"]:
            if "configMap" in mount:
                configs.update(index["ConfigMap", mount["configMap"]["name"]]["data"])
    scrape, = yaml.safe_load(configs["prometheus.yml"])["scrape_configs"]
    check(scrape["authorization"]["credentials_file"] == "/run/monitor/token", "missing bearer")
    check(scrape["http_headers"]["X-User-Id"]["values"] == ["metrics_reader"], "missing actor")
    check(scrape["follow_redirects"] is False, "redirect with secret")
    check(scrape["kubernetes_sd_configs"][0]["namespaces"]["own_namespace"], "cluster-level discovery")
    check(index["Role", "discover-rerag"]["rules"][0]["resources"] == ["pods"], "discovery scope")
    command(promtool, "check", "config", "--syntax-only", ROOT / "prometheus.yml")
    panels = json.loads(configs["service.json"])["panels"]
    alerts = yaml.safe_load(configs["alerts.yaml"])["groups"][0]["rules"]
    source, = yaml.safe_load(configs["datasources.yaml"])["datasources"]
    check(all(p["datasource"]["uid"] == source["uid"] for p in panels), "missing Grafana datasource")
    expressions = [p["targets"][0]["expr"] for p in panels]
    for rule in alerts:
        query, threshold = rule["data"]
        check(query["datasourceUid"] == source["uid"] and threshold["model"]["expression"] == query["refId"]
              and threshold["refId"] == rule["condition"], "bad alert reference")
        expressions.append(query["model"]["expr"])
    for expression in expressions:
        command(promtool, "--experimental", "promql", "format", expression)
    print(f"Prometheus config, {len(panels)} panels and {len(alerts)} alert expressions parsed")
    tests = {
        "evaluation_interval": "1m",
        "tests": [{
            "interval": "1m",
            "input_series": [
                {"series": 'up{job="rerag",role="api"}', "values": "1 1 0 0 0 0"},
                {"series": 'rerag_traffic_duration_seconds_count{job="rerag",role="api",lane="sse",result="limited"}',
                 "values": "0+3x5"},
                {"series": 'rerag_traffic_duration_seconds_count{job="rerag",role="api",lane="sse",result="served"}',
                 "values": "0+10x5"},
            ],
            "promql_expr_test": [
                {"expr": expressions[-2], "eval_time": "1m", "exp_samples": [{"labels": "{}", "value": 1}]},
                {"expr": expressions[-2], "eval_time": "5m", "exp_samples": [{"labels": "{}", "value": 0}]},
                {"expr": expressions[-1], "eval_time": "5m", "exp_samples": [{"labels": '{lane="sse"}', "value": 15}]},
            ],
        }],
    }
    with TemporaryDirectory() as folder:
        test = Path(folder) / "alert-tests.yml"
        test.write_text(yaml.safe_dump(tests), encoding="utf-8")
        command(promtool, "test", "rules", test)
    print("3 synthetic alert samples passed: API up, API down, 15 rejected SSE requests")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--kubectl", default="kubectl")
    parser.add_argument("--promtool", default="promtool")
    args = parser.parse_args()
    rendered = command(args.kubectl, "kustomize", ROOT)
    objects = list(yaml.safe_load_all(rendered))
    index = {(obj["kind"], obj["metadata"]["name"]): obj for obj in objects}
    check(len(objects) == len(index), "duplicate resource")
    check(all(o["kind"] != "Secret" and (o["kind"] == "Namespace" or o["metadata"]["namespace"] == "rerag")
              for o in objects), "embedded secrets or wrong namespace")
    roles(index)
    print(f"Kustomize: {len(objects)} resources, API and worker isolation verified")
    bad = copy.deepcopy(index)
    bad["Service", "rerag-api"]["spec"]["selector"]["role"] = "worker"
    try:
        roles(bad)
    except ValueError as error:
        check(str(error) == "selector mismatch", "unexpected failure")
        print("Negative control: API targeting worker rejected")
    else:
        raise ValueError("wrong Service passed")
    for obj in objects:
        kubernetes_validate.validate(obj, "1.34.0", strict=True)
    print(f"Kubernetes 1.34 strict schema: {len(objects)} resources passed")
    monitoring(index, args.promtool)


if __name__ == "__main__":
    main()
