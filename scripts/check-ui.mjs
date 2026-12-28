// Read-only checks for the loopback workspace and the standard Spring Boot entry point.
import assert from 'node:assert/strict';
const base='http://127.0.0.1:18180',boot='http://127.0.0.1:18080';
const read=(url,headers={})=>fetch(url,{headers,redirect:'error',signal:AbortSignal.timeout(10000)});
for(const [target,kind] of [[base,'local'],[boot,'manual']]){
 const response=await read(target+'/');
 assert.equal(response.status,200);
 assert.ok((await response.text()).includes('name="rerag-access" content="'+kind+'"'));
 for(const file of ['mark.svg','workspace.js','workspace.css']){
   const r=await read(target+'/'+file);
   assert.equal(r.status,200);
   assert.ok((await r.text()).length>100);
 }
}
for (const page of ['/lab.html','/console.html','/iam.html','/iam.js','/iam.css']) assert.equal((await read(boot+page)).status,200);
assert.equal((await read(boot+'/api/v1/iam/directory')).status,401);
assert.equal((await read(base+'/api/v1/iam/directory',{'X-Rerag-UI':'course'})).status,404);
const admin=await read(boot+'/admin/index.html');
assert.equal(admin.status,200);
assert.ok((await admin.text()).includes('id="app"'));
assert.equal((await read(boot+'/api/v1/admin/activity')).status,401);
assert.equal((await read(base+'/api/v1/admin/activity',{'X-Rerag-UI':'course'})).status,404);
const docs='/api/v1/knowledge-bases/course/documents';
assert.equal((await read(boot+docs)).status,401);
assert.equal((await read(base+docs)).status,403);
const headers={'X-Rerag-UI':'course'};
const r=await read(base+docs,headers);
assert.equal(r.status,200);
const catalog=await r.json();
assert.ok(Array.isArray(catalog.documents));
assert.equal((await read(base+'/api/v1/platform/status',headers)).status,404);
console.log('UI OK · authenticated documents:',catalog.documents.length);
