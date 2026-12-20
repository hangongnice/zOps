package com.aiops.alert;

import jakarta.persistence.*;

@Entity
@Table(name="alert_push_route",indexes=@Index(columnList="priority"),
    uniqueConstraints=@UniqueConstraint(columnNames={"owner_id","priority","channel_id","recipient"}))
public class AlertPushRoute {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="owner_id",nullable=false) Long ownerId;
    @Column(length=2,nullable=false) String priority;
    @Column(name="channel_id",length=36,nullable=false) String channelId;
    @Column(length=12,nullable=false) String provider;
    @Column(length=200,nullable=false) String recipient;
    @Column(nullable=false) long generation;
}
