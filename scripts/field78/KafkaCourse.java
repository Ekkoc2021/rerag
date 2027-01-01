import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.*;

import org.apache.kafka.common.serialization.*;

public class KafkaCourse {
    final String brokers;
    final Admin admin;
    final Producer<String,String> producer;
    static final Duration WAIT=Duration.ofSeconds(12);

    KafkaCourse(String brokers) {
        this.brokers = brokers;
        admin=Admin.create(Map.of("bootstrap.servers",brokers,"default.api.timeout.ms","30000"));
        var props=new Properties();
        props.put("bootstrap.servers",brokers);
        props.put("acks","all");
        props.put("enable.idempotence","true");
        props.put("request.timeout.ms","3000");
        props.put("delivery.timeout.ms","10000");
        producer=new KafkaProducer<>(props,new StringSerializer(),new StringSerializer());
    }

    KafkaConsumer<String,String> reader(String group, String reset, int count) {
        var p=new Properties();
        p.put("bootstrap.servers",brokers);
        p.put("group.id",group);
        p.put("enable.auto.commit","false");
        p.put("auto.offset.reset",reset);
        p.put("max.poll.records",String.valueOf(count));
        p.put("session.timeout.ms","6000");
        p.put("heartbeat.interval.ms","1000");
        p.put("default.api.timeout.ms","15000");
        p.put("partition.assignment.strategy",RangeAssignor.class.getName());
        return new KafkaConsumer<>(p,new StringDeserializer(),new StringDeserializer());
    }

    static void require(boolean ok,String what) {
        if(!ok) throw new AssertionError(what);
    }
    interface Condition { boolean test() throws Exception; }
    static void until(String label,Condition condition) throws Exception {
        long limit=System.nanoTime()+Duration.ofSeconds(35).toNanos();
        while(System.nanoTime()<limit) {
            try {
                if(condition.test()) return;
            } catch(ExecutionException transientFailure) {
                // A controller acknowledgement can precede metadata propagation to all brokers.
                if (!(transientFailure.getCause() instanceof org.apache.kafka.common.errors.RetriableException))
                    throw transientFailure;
            }
            Thread.sleep(120);
        }
        throw new IllegalStateException("Timeout "+label);
    }
    TopicDescription description(String name) throws Exception {
        return admin.describeTopics(List.of(name)).allTopicNames().get().get(name);
    }
    void create(String topic) throws Exception {
        admin.createTopics(List.of(new NewTopic(topic,3,(short)3))).all().get();
        until("replicas",()->description(topic).partitions().stream().allMatch(p->p.leader()!=null && p.isr().size()==3));
    }
    RecordMetadata send(String topic, Integer partition,String key,String value) throws Exception {
        return producer.send(new ProducerRecord<>(topic,partition,key,value)).get(14,TimeUnit.SECONDS);
    }
    void fill(String topic,int n) throws Exception {
        for(int i=0;i<n;i++) send(topic,0,"doc-"+i,"v"+i);
    }
    static ConsumerRecords<String,String> fetch(KafkaConsumer<String,String> c) throws Exception {
        long limit=System.nanoTime()+WAIT.toNanos();
        while(System.nanoTime()<limit) {
            var rows=c.poll(Duration.ofMillis(300));
            if(!rows.isEmpty()) return rows;
        }
        throw new IllegalStateException("No record");
    }
    static long saved(KafkaConsumer<String,String> c, TopicPartition p) {
        var m=c.committed(Set.of(p)).get(p);
        return m==null?-1:m.offset();
    }
    static void pass(int id,String detail) { System.out.printf("PASS %02d %s%n",id,detail); }

    void group(String topic,boolean takeover) throws Exception {
        // The consumers are driven on one thread. No consumer is shared across threads.
        var readers=new ArrayList<KafkaConsumer<String,String>>();
        try {
            for(int i=0;i<(takeover?2:4);i++){
                var c=reader("members-"+topic,"earliest",1);
                c.subscribe(List.of(topic));
                readers.add(c);
            }
            until("stable assignments",()->{
                for(var c:readers)c.poll(Duration.ofMillis(120));
                var all=new HashSet<TopicPartition>();
                int size=0;
                for(var c:readers) {all.addAll(c.assignment());size+=c.assignment().size();}
                var group=admin.describeConsumerGroups(List.of("members-"+topic)).all().get().get("members-"+topic);
                return group.members().size()==readers.size() && group.state().toString().equalsIgnoreCase("stable")
                    && all.size()==3 && size==3 && (takeover?readers.stream().allMatch(c->!c.assignment().isEmpty()):true);
            });
            var sizes=readers.stream().map(c->c.assignment().size()).sorted().toList();
            if(!takeover) {
                require(sizes.equals(List.of(0,1,1,1)),"partition fanout");
                pass(5,"partitionsByMember="+sizes);
            } else {
                var leaving=readers.removeFirst();
                int before=readers.getFirst().assignment().size();
                leaving.close(Duration.ofSeconds(4));
                until("rejoin",()->{
                    readers.getFirst().poll(Duration.ofMillis(300));
                    return readers.getFirst().assignment().size()==3;
                });
                pass(14,"two members="+sizes+" survivorBefore="+before+" afterLeave=3");
            }
        } finally {for(var c:readers)c.close(Duration.ofSeconds(3));}
    }

    void run(int n) throws Exception {
        String topic="classroom-"+n;
        create(topic);
        var p=new TopicPartition(topic,0);
        var group="ingest-"+n;
        switch(n) {
            case 1 -> {
                var parts=description(topic).partitions();
                require(parts.size()==3 && parts.stream().allMatch(x->x.replicas().size()==3),"topology");
                pass(n,"topic="+topic+" partitions=3 replicas=3 ISR=3");
            }
            case 2 -> {
                var id=UUID.randomUUID().toString();
                var receipt=send(topic,null,id,id);
                require(receipt.offset()==0,"producer receipt");
                pass(n,"acks=all partition="+receipt.partition()+" offset=0 consumers=0");
            }
            case 3 -> {
                fill(topic,2);
                try(var c=reader(group,"earliest",1)){
                    c.subscribe(List.of(topic));
                    var record=fetch(c).iterator().next();
                    require(record.offset()==0 && c.position(p)==1 && saved(c,p)==-1,"before");
                    c.commitSync();
                    require(saved(c,p)==1,"after");
                    pass(n,"read=0 position=1 committed=absent -> 1");
                }
            }
            case 4 -> {
                var first=send(topic,null,"X7","v1");
                var second=send(topic,null,"X7","v2");
                var other=send(topic,(first.partition()+1)%3,"X7","explicit");
                require(first.partition()==second.partition() && second.offset()==1 && other.offset()==0,"routing");
                pass(n,"key=X7 p"+first.partition()+" offsets=[0,1] explicit=p"+other.partition()+" offset=0");
            }
            case 5 -> group(topic,false);
            case 6 -> {
                fill(topic,2);
                for(String g:List.of(group,"observer")){
                    try(var c=reader(g,"earliest",1)){
                        c.subscribe(List.of(topic));
                        require(fetch(c).iterator().next().offset()==0,"new group");
                        c.commitSync();
                    }
                }
                pass(n,"ingest first=0 observer first=0 both committed=1");
            }
            case 7 -> {
                fill(topic,2);
                try(var c=reader(group,"latest",1)){
                    c.assign(List.of(p));
                    require(c.position(p)==2,"latest");
                    c.seek(p,1);c.commitSync();
                }
                try(var c=reader(group,"earliest",1)){
                    c.assign(List.of(p));
                    require(fetch(c).iterator().next().offset()==1,"committed beats reset");
                    pass(n,"latest=2 seek=1 commit=1 reopenWithEarliest=1");
                }
            }
            case 8 -> {
                fill(topic,1);
                var completed=new HashSet<String>();
                for(int i=0;i<2;i++)try(var c=reader(group,"earliest",1)){
                    c.subscribe(List.of(topic));
                    var record=fetch(c).iterator().next();
                    require(record.offset()==0 && completed.add(record.value())==(i==0),"replay");
                    if(i==1)c.commitSync();
                }
                pass(n,"closeWithoutCommit=true offsets=[0,0] inMemoryWrites="+completed.size());
            }
            case 9 -> {
                var id=UUID.randomUUID().toString();
                var a=send(topic,null,id,id);
                var b=send(topic,null,id,id);
                require(a.partition()==b.partition() && a.offset()==0 && b.offset()==1,"application resend");
                pass(n,"two send calls same UUID offsets=[0,1] producerIdempotence=true");
            }
            case 10 -> {
                fill(topic,3);
                for(boolean safe:List.of(false,true))try(var c=reader(group+safe,"earliest",3)){
                    c.assign(List.of(p));
                    var batch=fetch(c);
                    require(batch.count()==3,"need full batch");
                    var first=batch.iterator().next();
                    if(safe)c.commitSync(Map.of(p,new OffsetAndMetadata(first.offset()+1)));
                    else c.commitSync();
                    require(saved(c,p)==(safe?1:3),"checkpoint");
                }
                pass(n,"fetched=3 processed=1 unsafe=3 explicit=1");
            }
            case 11 -> {
                String bad=topic+"-quarantine";create(bad);
                send(topic,0,"bad","not-a-uuid");
                fill(topic,1);
                try(var c=reader(group,"earliest",1)){
                    c.assign(List.of(p));
                    var r=fetch(c).iterator().next();
                    try{UUID.fromString(r.value());throw new AssertionError();}
                    catch(IllegalArgumentException invalid){
                        send(bad,0,r.key(),r.topic()+"/"+r.partition()+"/"+r.offset());
                        c.commitSync();
                    }
                    require(fetch(c).iterator().next().offset()==1,"poison record");
                    c.assign(List.of(new TopicPartition(bad,0)));
                    require(fetch(c).iterator().next().value().endsWith("/0/0"),"quarantine");
                    pass(n,"quarantined=1 next=1 sourcePositionRetained=true");
                }
            }
            case 12 -> {
                fill(topic,1);
                try(var c=reader(group,"earliest",1)){
                    c.assign(List.of(p));var r=fetch(c).iterator().next();
                    // A local file stands in for the outbox's persistent retry status.
                    var file=Path.of("retry.txt");
                    Files.writeString(file,"QUEUED "+r.offset(),StandardOpenOption.CREATE_NEW);
                    c.commitSync();
                    long lag=c.endOffsets(Set.of(p)).get(p)-saved(c,p);
                    require(lag==0 && Files.readString(file).equals("QUEUED 0"),"retry");
                    Files.writeString(file,"DONE");
                    require(saved(c,p)==1,"retry did not touch group");
                    pass(n,"lag=0 durableRetry=QUEUED -> DONE checkpoint=1");
                }
            }
            case 13 -> {
                for(int i=0;i<30;i++)send(topic,0,"hot","event");
                try(var c=reader(group,"earliest",5)){
                    c.assign(List.of(p));
                    int read=fetch(c).count(); c.commitSync();
                    long end=c.endOffsets(Set.of(p)).get(p);
                    require(end==30 && end-saved(c,p)==25,"lag");
                    while(read<end)read+=fetch(c).count();
                    c.commitSync();require(saved(c,p)==30,"caught up");
                    pass(n,"backlog=[30,0,0] afterBatch=25 afterDrain=0");
                }
            }
            case 14 -> group(topic,true);
            case 15 -> {
                fill(topic,1);
                int leader=description(topic).partitions().getFirst().leader().id();
                Files.writeString(Path.of("leader"),String.valueOf(leader),StandardOpenOption.CREATE_NEW);
                until("leader election",()->{
                    var info=description(topic).partitions().getFirst();
                    return info.leader()!=null && info.leader().id()!=leader && info.isr().size()==2;
                });
                var next=description(topic).partitions().getFirst().leader().id();
                require(send(topic,0,"next","v1").offset()==1,"surviving write");
                try(var c=reader(group,"earliest",1)){
                    c.assign(List.of(p)); c.seek(p,0);
                    require(fetch(c).iterator().next().value().equals("v0"),"old record");
                    require(fetch(c).iterator().next().value().equals("v1"),"new record");
                }
                pass(n,"leader="+leader+" -> "+next+" ISR=2 beforeAndAfterReadable=true");
            }
            default -> throw new IllegalArgumentException();
        }
    }

    public static void main(String[] args) throws Exception {
        var course=new KafkaCourse(args[0]);
        try {
            until("3 nodes",()->course.admin.describeCluster().nodes().get().size()==3);
            for(int i=1;i<=15;i++)if(args[1].equals("all")||Integer.parseInt(args[1])==i)course.run(i);
        } finally {
            course.producer.close(Duration.ofSeconds(3));
            course.admin.close(Duration.ofSeconds(3));
        }
    }
}
