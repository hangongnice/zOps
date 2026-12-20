package com.aiops.gateway;

import jakarta.persistence.*;

@Entity
@Table(name="message_gateway_delivery", uniqueConstraints=@UniqueConstraint(columnNames={"channel_id","category","event_key","recipient"}),
    indexes={@Index(columnList="state,next_ms,id"), @Index(columnList="owner_id,id")})
class GatewayHomeDelivery {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="owner_id",nullable=false) Long ownerId;
    @Column(name="channel_id",length=36,nullable=false) String channelId;
    @Column(nullable=false) long generation;
    @Column(length=12,nullable=false) String provider;
    @Column(length=200,nullable=false) String recipient;
    @Column(length=16,nullable=false) String category;
    @Column(name="event_key",length=100,nullable=false) String eventKey;
    @Column(name="host_id",nullable=false) Long hostId;
    @Column(name="approval_id") Long approvalId;
    @Column(columnDefinition="TEXT",nullable=false) String content;
    @Column(length=12,nullable=false) String state="QUEUED";
    @Column(length=160,nullable=false) String reason="";
    @Column(nullable=false) int attempts;
    @Column(name="created_ms",nullable=false) long created;
    @Column(name="updated_ms",nullable=false) long updated;
    @Column(name="next_ms",nullable=false) long nextAttempt;
    @Column(name="expires_ms",nullable=false) long expires;
}
