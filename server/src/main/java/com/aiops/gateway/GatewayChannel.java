package com.aiops.gateway;

import jakarta.persistence.*;

@Entity
@Table(name="message_gateway_channel", uniqueConstraints=@UniqueConstraint(columnNames={"owner_id","provider"}))
class GatewayChannel {
    @Id @Column(length=36) String id;
    @Column(name="owner_id",nullable=false) Long ownerId;
    @Column(nullable=false,length=12) String provider;
    @Column(name="app_id",nullable=false) String appId = "";
    @Column(name="app_slot",unique=true,length=64) String appSlot;
    @Column(name="secret_data",columnDefinition="TEXT") String secret;
    @Column(name="verification_data",columnDefinition="TEXT") String verification;
    @Column(name="encrypt_key_data",columnDefinition="TEXT") String encryptKey;
    @Column(name="allowed_sender",columnDefinition="TEXT",nullable=false) String allowedSender = "";
    @Column(nullable=false) boolean enabled;
    @Column(nullable=false) long generation;
    @Column(name="poll_cursor",columnDefinition="TEXT") String cursor;
    @Column(nullable=false) String status = "未配置";
    @Column(name="transport_mode",nullable=false,length=16) String transportMode = "webhook";
    @Column(name="notify_events",nullable=false,length=64) String notifyEvents = "alert";
}
