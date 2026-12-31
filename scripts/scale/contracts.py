"""Run the optional service contract suites against new, disposable test containers only."""
import os
import secrets
import subprocess
from check import ROOT

tag = secrets.token_hex(6)
pg, es = secrets.token_hex(24), secrets.token_hex(24)


def remote(action):
    script = (ROOT/'deploy/scale/contracts.sh').read_text(encoding='utf8')
    opts = ['ssh','-T','-o','ConnectTimeout=8','-o','StrictHostKeyChecking=yes']
    if (ROOT/'.m2/rerag-lab-known-hosts').exists():
        opts += ['-o','UserKnownHostsFile=.m2/rerag-lab-known-hosts']
    subprocess.run([*opts, 'ekko@192.168.1.8', 'bash -s -- '+tag+' '+action],
                   input=(f'pg={pg}\nes={es}\n'+script).encode(), cwd=ROOT, check=True, timeout=175)


if __name__ == '__main__':
    try:
        remote('start')
        env = dict(os.environ, RERAG_PG_URL='jdbc:postgresql://192.168.1.8:15451/rerag_it',
                   RERAG_PG_USER='rerag_it', RERAG_PG_PASSWORD=pg, RERAG_ES_URL='http://192.168.1.8:15452',
                   RERAG_ES_USERNAME='elastic', RERAG_ES_PASSWORD=es)
        env.pop('RERAG_ES_API_KEY', None)
        cmd = ['mvn.cmd' if os.name=='nt' else 'mvn','-B','-ntp','-f','rerag-app/pom.xml','-pl','rerag-service',
               '-am','-Dtest=Jdbc*PostgresTest,ElasticsearchEvidenceIndexContractTest',
               '-Dsurefire.failIfNoSpecifiedTests=false','-Dmaven.repo.local='+str(ROOT/'.m2/repository')]
        if (ROOT/'.m2/polish-offline.xml').exists():
            cmd.extend(['-o','-s','.m2/polish-offline.xml'])
        with (ROOT/'.m2/contracts.log').open('wb') as log:
            subprocess.run(cmd+['test'], env=env, cwd=ROOT, stdout=log, stderr=log, check=True)
    finally:
        remote('stop')
