"""The same artifact is deployed in two roles. Workers never serve business routes."""
from check import app, call, probe, CASES, save

with app(18664, '--rerag.role=api') as api, app(18674, '--rerag.role=worker') as worker:
    rows = [probe(api, CASES[2], True)]
    for path, user, status in [('/api/v1/iam/me','learner',404),('/actuator/health',None,200),
                               ('/actuator/prometheus','curator',200),('/actuator/prometheus','learner',403)]:
        code = call(worker, path, user=user)[0]
        rows.append(dict(worker=path, user=user, status=code, ok=code==status))
    save('64/functional.json', rows)
