package org.bukkit.craftbukkit.entity;

import java.util.Objects;
import org.bukkit.entity.HumanEntity;
import org.bukkit.permissions.PermissibleBase;

/**
 * Narrow, independently implemented compatibility point for Bukkit permissions plugins
 * which install their PermissibleBase on the player. No NMS handle is exposed.
 */
public abstract class CraftHumanEntity implements HumanEntity {
    private volatile PermissibleBase perm;
    protected final void bind(PermissibleBase initial) {
        if (perm!=null) throw new IllegalStateException("Player permissions already initialized");
        perm=Objects.requireNonNull(initial);
    }
    public final void initializePermissions(PermissibleBase initial) { bind(initial); }
    public final PermissibleBase permissionDelegate() { return Objects.requireNonNull(perm); }
}
