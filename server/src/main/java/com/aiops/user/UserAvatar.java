package com.aiops.user;

import jakarta.persistence.*;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

@Entity
@Table(name = "user_avatar")
class UserAvatar {
    @Id
    @Column(name = "user_id")
    private Long userId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    @OnDelete(action = OnDeleteAction.CASCADE)
    private SysUser user;

    @Lob
    @Column(name = "image_png", nullable = false, columnDefinition = "MEDIUMBLOB")
    private byte[] image;

    protected UserAvatar() {}

    UserAvatar(SysUser user, byte[] image) {
        this.user = user;
        this.image = image;
    }

    byte[] image() { return image; }
    void replace(byte[] value) { image = value; }
}
