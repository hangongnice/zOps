package com.aiops.gateway;

import jakarta.persistence.*;

@Entity
@Table(name="message_gateway_message", uniqueConstraints=@UniqueConstraint(columnNames={"channel_id","event_key"}))
class GatewayMessage {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="channel_id",nullable=false,length=36) String channelId;
    @Column(name="event_key",nullable=false,length=64) String eventKey;
    @Column(nullable=false) long generation;
    @Column(name="inbound_id",nullable=false) String inboundId;
    @Column(nullable=false) String sender;
    @Column(name="thread_id",nullable=false) String thread;
    @Column(name="reply_context",columnDefinition="TEXT") String replyContext;
    @Column(name="text_data",columnDefinition="TEXT",nullable=false) String text;
    @Column(name="answer_data",columnDefinition="TEXT") String answer;
    @Column(name="media_json",columnDefinition="MEDIUMTEXT") String mediaJson;
    @Column(nullable=false) boolean urgent;
    @Column(nullable=false,length=16) String state;
    @Column(name="created_ms",nullable=false) long created;
    @Column(name="updated_ms",nullable=false) long updated;
}
