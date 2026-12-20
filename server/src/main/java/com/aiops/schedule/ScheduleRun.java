package com.aiops.schedule;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "schedule_run")
public class ScheduleRun {
    @Id @Column(length = 36) String id;
    @Column(name = "task_id", nullable = false) Long taskId;
    @Column(name = "started_at", nullable = false) Instant startedAt;
    @Column(name = "finished_at") Instant finishedAt;
    @Column(name = "trigger_type", length = 12, nullable = false) String trigger;
    @Column(length = 12, nullable = false) String state;
    @Column(columnDefinition = "TEXT") String result;

    public String getId() { return id; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public String getTrigger() { return trigger; }
    public String getState() { return state; }
    public String getResult() { return result; }
}
