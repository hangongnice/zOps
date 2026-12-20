package com.aiops.alert;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name="alert_push_delivery", indexes={@Index(columnList="state,priority,id"),@Index(columnList="owner_id,id")},
    uniqueConstraints=@UniqueConstraint(columnNames={"alert_id","channel_id","recipient"}))
public class AlertPushDelivery {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="alert_id",nullable=false) Long alertId;
    @Column(name="owner_id",nullable=false) Long ownerId;
    @Column(name="channel_id",length=36,nullable=false) String channelId;
    @Column(length=12,nullable=false) String provider;
    @Column(length=200,nullable=false) String recipient;
    @Column(nullable=false) long generation;
    @Column(length=2,nullable=false) String priority;
    @Column(nullable=false,length=650) String content;
    @Column(nullable=false,length=12) String state;
    @Column(nullable=false,length=160) String reason="";
    @Column(name="updated_at",nullable=false) Instant updated;
    @Column(name="created_at",nullable=false) Instant created;
    @Column(name="next_attempt_at",nullable=false) Instant nextAttempt;
}
