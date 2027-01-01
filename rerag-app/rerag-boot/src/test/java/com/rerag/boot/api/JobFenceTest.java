package com.rerag.boot.api;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class JobFenceTest {
    @Test void lateWorkerCannotCommit() {
        var db = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1"));
        db.execute("create table ingestion_job(id uuid primary key,lease uuid,state text,available timestamp)");
        UUID id = UUID.randomUUID(), first = UUID.randomUUID(), next = UUID.randomUUID();
        db.update("insert into ingestion_job values(?,?,'RUNNING',dateadd('minute',-1,current_timestamp))",id,first);
        var done = "update ingestion_job set state='DONE',lease=null ";
        assertFalse(JobFence.finish(db,done,id,first));
        db.update("update ingestion_job set available=dateadd('minute',10,current_timestamp),lease=?",next);
        assertFalse(JobFence.finish(db,done,id,first));
        assertTrue(JobFence.finish(db,done,id,next));
        assertFalse(JobFence.finish(db,done,id,next));
        db.update("update ingestion_job set state='FAILED',lease=?",first);
        assertFalse(JobFence.finish(db,done,id,first));
    }
}
