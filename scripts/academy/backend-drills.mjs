// Each tuple describes one Java exercise. The solution and starter share identical executable checks.
const drills = [
  ['按授权空间和渠道筛选课程报价，未知渠道或无授权时拒答。',
   'int quote(boolean allowed, String channel)',
   'return !allowed ? -1 : switch (channel) { case "shop" -> 30; case "app" -> 10; default -> -1; };',
   ['quote(true,"shop")==30','quote(true,"app")==10','quote(true,"kiosk")==-1','quote(false,"shop")==-1']],
  ['依次判断协议失败、错误放行、正确拒答、误拒答、无引用和待核实答案。',
   'String classify(int status, boolean answered, int cites, boolean shouldRefuse)',
   'if (status != 200) return "HTTP";\nif (shouldRefuse) return answered ? "UNSAFE" : "REFUSED";\nif (!answered) return "FALSE_REFUSAL";\nreturn cites > 0 ? "VERIFY" : "NO_CITE";',
   ['classify(503,false,0,true).equals("HTTP")','classify(200,true,1,true).equals("UNSAFE")','classify(200,false,0,true).equals("REFUSED")','classify(200,false,0,false).equals("FALSE_REFUSAL")','classify(200,true,0,false).equals("NO_CITE")','classify(200,true,1,false).equals("VERIFY")']],
  ['按项目协议检查事件号从 1 连续递增，最后一个且只有一个 final。允许拒答没有 delta。',
   'boolean complete(List<String> events)',
   'for (int i=0; i<events.size(); i++) {\n    String name = events.get(i);\n    if (!name.startsWith((i+1)+":") || name.endsWith(":final") != (i==events.size()-1)) return false;\n}\nreturn events.size()>1 && events.getFirst().equals("1:open");',
   ['complete(List.of("1:open","2:final"))','!complete(List.of("1:open","2:final","2:final"))','!complete(List.of("1:open","3:final"))','!complete(List.of("1:open"))']],
  ['异步受理只能收非空 TXT 或 Markdown，按 UTF-8 字节长度校验 2 MiB 上限。',
   'boolean accepts(String filename, String content)',
   'return filename.toLowerCase(Locale.ROOT).matches(".+[.](txt|md|markdown)")\n    && !content.isBlank() && content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=2097152;',
   ['accepts("a.MD","手册")','!accepts("a.pdf","手册")','!accepts("a.txt"," ")','!accepts("a.md","价".repeat(700000))','accepts("a.txt","x".repeat(2097152))']],
  ['计算本机还可使用的毫秒数。Redis 往返时间要扣除，不能超过本机上限。',
   'long lifetime(long remaining, long elapsed, long localMax)',
   'return Math.max(0, Math.min(remaining, localMax)-elapsed);',
   ['lifetime(2000,300,10000)==1700','lifetime(20000,300,10000)==9700','lifetime(10,30,10000)==0']],
  ['只允许同一租约持有人在知识代次仍匹配时发布。',
   'boolean allow(String owner, String caller, long epoch, long requested)',
   'return owner!=null && owner.equals(caller) && epoch==requested;',
   ['allow("a","a",1,1)','!allow("b","a",1,1)','!allow(null,"a",1,1)','!allow("a","a",2,1)']],
  ['间隔 1000ms、突发 2。联合试算用户和租户，拒绝时两个值都不改。',
   'boolean charge(long[] previous, long now)',
   'long a = Math.max(previous[0], now)+1000, b = Math.max(previous[1],now)+1000;\nif (Math.max(a,b)>now+2000) return false;\nprevious[0]=a; previous[1]=b; return true;',
   ['charge(new long[]{0,0},0)','!charge(new long[]{0,2000},0)','charge(new long[]{2000,2000},1000)','java.util.stream.Stream.of(new long[]{0,2000}).allMatch(x->!charge(x,0) && x[0]==0 && x[1]==2000)']],
  ['Kafka 的 offset 只在分区内定位。找出同一任务号所有位置，不能只保留最后一次。',
   'List<String> locate(List<List<String>> partitions, String job)',
   'List<String> result=new ArrayList<>();\nfor(int p=0;p<partitions.size();p++) {\n    var rows=partitions.get(p);\n    for(int i=0;i<rows.size();i++) if(rows.get(i).equals(job)) result.add(p+":"+i);\n}\nreturn result;',
   ['locate(List.of(List.of("A","C","A"),List.of("B","A")),"A").equals(List.of("0:0","0:2","1:1"))','locate(List.of(),"B").isEmpty()']],
  ['同一分区取回的 offset 已升序排列，可能有空洞。只越过连续处理完成的前缀，全部完成时返回客户端下一位置。',
   'long next(List<Long> fetched, Set<Long> done, long position)',
   'for(long offset:fetched) if(!done.contains(offset)) return offset;\nreturn position;',
   ['next(List.of(10L,11L,12L),Set.of(10L,12L),13)==11','next(List.of(10L,12L),Set.of(10L),13)==12','next(List.of(10L,12L),Set.of(10L,12L),14)==14']],
  ['出现运行时异常后，返回下次重试前的最短秒数。权限撤销或尝试用尽返回 -1。',
   'int retry(int attempts, boolean revoked)',
   'return revoked || attempts>=3 ? -1 : 3*attempts*attempts;',
   ['retry(1,false)==3','retry(2,false)==12','retry(3,false)==-1','retry(1,true)==-1']],
  ['模拟带租约的条件写回。只有正在运行、租约未过期且持有人匹配才允许完成。',
   'boolean finish(String state, String lease, String writer, long deadline, long now)',
   'return "RUNNING".equals(state) && lease!=null && lease.equals(writer) && now<deadline;',
   ['finish("RUNNING","a","a",10,9)','!finish("FAILED","a","a",10,9)','!finish("RUNNING","a","b",10,9)','!finish("RUNNING","a","a",10,10)']],
  ['用倒数排名融合统计某片段得分。每一路只取首次出现的位置，常数 60。',
   'double score(String id, List<List<String>> lists)',
   'double total=0;\nfor(var list:lists){int i=list.indexOf(id);if(i>=0) total+=1.0/(61+i);}\nreturn total;',
   ['Math.abs(score("X",List.of(List.of("X","B"),List.of("B","X")))-(1.0/61+1.0/62))<1e-9','score("Y",List.of(List.of("X")))==0']],
  ['拿不到许可返回 false，任务异常向外传播。仅在成功获取时释放一次。',
   'boolean run(java.util.concurrent.Semaphore slots, Runnable work)',
   'if(!slots.tryAcquire()) return false;\ntry { work.run(); return true; } finally { slots.release(); }',
   ['!run(new java.util.concurrent.Semaphore(0),()->{throw new AssertionError();})','java.util.stream.Stream.of(new java.util.concurrent.Semaphore(1)).allMatch(s->{try {run(s,()->{throw new IllegalStateException();});}catch(IllegalStateException e){return s.availablePermits()==1;}return false;})']],
  ['在就绪且未满的节点中选在途最少的一个，平局从 cursor 开始轮转，全部不可用返回 -1。',
   'int pick(boolean[] ready, int[] active, int limit, int cursor)',
   'int best=-1;\nfor(int k=0;k<active.length;k++){\n    int i=(cursor+k)%active.length;\n    if(ready[i] && active[i]<limit && (best<0 || active[i]<active[best])) best=i;\n}\nreturn best;',
   ['pick(new boolean[]{true,true},new int[]{1,1},2,1)==1','pick(new boolean[]{false,true},new int[]{0,2},2,0)==-1','pick(new boolean[]{true,true},new int[]{1,0},2,0)==1']],
  ['只有输入输出用量均有效时按回执结算。缺失保留预估，超出时也如实记录。',
   'long cost(long estimate, Integer input, Integer output)',
   'return input!=null && input>0 && output!=null && output>0 ? (long)input+output : estimate;',
   ['cost(3000,900,400)==1300','cost(3000,900,null)==3000','cost(20,19,5)==24','cost(30,null,0)==30']],
  ['算离散 P95，采用从 1 开始的 ceil(0.95*n)，空组返回 -1。不要改变原数据。',
   'long p95(long[] times)',
   'if(times.length==0) return -1;\nlong[] sorted=times.clone(); Arrays.sort(sorted);\nreturn sorted[(int)Math.ceil(.95*sorted.length)-1];',
   ['p95(new long[]{})==-1','p95(new long[]{5,1,3})==5','p95(new long[]{2000,900,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1})==900']],
  ['失败先看 error。权限撤销查授权，其他失败查依赖。首次通知等待超过 45 秒查数据库轮询，缺更新时间时索取证据。',
   'String inspect(String state, String error, Long ageSeconds)',
   'if(state.equals("FAILED")) return error==null?"MORE":error.equals("ACCESS_REVOKED")?"RIGHTS":"DEPENDENCY";\nif(ageSeconds==null) return "MORE";\nreturn ageSeconds>45?"POLLER":"BUS";',
   ['inspect("FAILED","ACCESS_REVOKED",null).equals("RIGHTS")','inspect("FAILED","IO",null).equals("DEPENDENCY")','inspect("QUEUED",null,null).equals("MORE")','inspect("QUEUED",null,45L).equals("BUS")','inspect("QUEUED",null,46L).equals("POLLER")']],
  ['只允许新版本覆盖同一渠道旧版本。同版本重放无副作用，其他渠道独立。',
   'boolean publish(Map<String,Integer> versions, String channel, int version)',
   'if(versions.getOrDefault(channel,0)>=version) return false;\nversions.put(channel,version);return true;',
   ['java.util.stream.Stream.of(new HashMap<String,Integer>()).allMatch(v->publish(v,"shop",2) && !publish(v,"shop",2) && !publish(v,"shop",1) && publish(v,"app",1) && v.get("shop")==2)']]
]

export function backendDrill(id) {
  const [task, signature, answer, checks] = drills[Number(id)-21]
  const name = 'Backend'+id
  const build = body => `import java.util.*;
public class ${name} {
    // ${task}
    static ${signature} {
        ${body.replaceAll('\n','\n        ')}
    }

    public static void main(String[] args) {
${checks.map((c,i)=>'        if (!('+c+')) throw new AssertionError("case '+(i+1)+'");').join('\n')}
        System.out.println("PASS ${id}");
    }
}
`
  return {id,name:name+'.java',task,starter:build('throw new UnsupportedOperationException("TODO '+id+'");'),solution:build(answer)}
}
