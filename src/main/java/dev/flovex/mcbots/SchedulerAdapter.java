package dev.flovex.mcbots;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Cross-platform scheduler bridge. Folia/Paper schedulers are discovered at runtime
 * so the same jar can still load on Spigot, which does not expose those APIs.
 */
public final class SchedulerAdapter {
    private SchedulerAdapter() {}

    public interface TaskHandle {
        void cancel();
    }

    private static final TaskHandle NOOP = () -> {};

    public static TaskHandle repeatGlobal(Plugin plugin, Runnable action, long delay, long period) {
        Object scheduler = scheduler("getGlobalRegionScheduler");
        if (scheduler != null) {
            Object task = invoke(scheduler, "runAtFixedRate",
                    new Class<?>[]{Plugin.class, Consumer.class, long.class, long.class},
                    plugin, (Consumer<Object>) ignored -> safe(action), Math.max(1L, delay), Math.max(1L, period));
            return wrap(task);
        }
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(plugin, () -> safe(action),
                Math.max(1L, delay), Math.max(1L, period));
        return task::cancel;
    }

    public static TaskHandle laterGlobal(Plugin plugin, Runnable action, long delay) {
        Object scheduler = scheduler("getGlobalRegionScheduler");
        if (scheduler != null) {
            Object task = invoke(scheduler, "runDelayed",
                    new Class<?>[]{Plugin.class, Consumer.class, long.class},
                    plugin, (Consumer<Object>) ignored -> safe(action), Math.max(1L, delay));
            return wrap(task);
        }
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> safe(action), Math.max(1L, delay));
        return task::cancel;
    }

    public static TaskHandle runGlobal(Plugin plugin, Runnable action) {
        Object scheduler = scheduler("getGlobalRegionScheduler");
        if (scheduler != null) {
            Object task = invoke(scheduler, "run",
                    new Class<?>[]{Plugin.class, Consumer.class},
                    plugin, (Consumer<Object>) ignored -> safe(action));
            return wrap(task);
        }
        BukkitTask task = Bukkit.getScheduler().runTask(plugin, () -> safe(action));
        return task::cancel;
    }

    public static TaskHandle laterEntity(Plugin plugin, Entity entity, Runnable action, long delay) {
        if (entity == null) return NOOP;
        Object entityScheduler = invoke(entity, "getScheduler", new Class<?>[0]);
        if (entityScheduler != null) {
            Object task = invoke(entityScheduler, "runDelayed",
                    new Class<?>[]{Plugin.class, Consumer.class, Runnable.class, long.class},
                    plugin, (Consumer<Object>) ignored -> safe(action), (Runnable) () -> {}, Math.max(1L, delay));
            return wrap(task);
        }
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> safe(action), Math.max(1L, delay));
        return task::cancel;
    }

    public static TaskHandle runEntity(Plugin plugin, Entity entity, Runnable action) {
        if (entity == null) return NOOP;
        Object entityScheduler = invoke(entity, "getScheduler", new Class<?>[0]);
        if (entityScheduler != null) {
            Object task = invoke(entityScheduler, "run",
                    new Class<?>[]{Plugin.class, Consumer.class, Runnable.class},
                    plugin, (Consumer<Object>) ignored -> safe(action), (Runnable) () -> {});
            return wrap(task);
        }
        BukkitTask task = Bukkit.getScheduler().runTask(plugin, () -> safe(action));
        return task::cancel;
    }

    public static TaskHandle runRegion(Plugin plugin, World world, int chunkX, int chunkZ, Runnable action) {
        Object scheduler = scheduler("getRegionScheduler");
        if (scheduler != null) {
            Object task = invoke(scheduler, "run",
                    new Class<?>[]{Plugin.class, World.class, int.class, int.class, Consumer.class},
                    plugin, world, chunkX, chunkZ, (Consumer<Object>) ignored -> safe(action));
            return wrap(task);
        }
        BukkitTask task = Bukkit.getScheduler().runTask(plugin, () -> safe(action));
        return task::cancel;
    }

    public static boolean isOwnedByCurrentRegion(Location location) {
        try {
            Method method = Bukkit.class.getMethod("isOwnedByCurrentRegion", Location.class);
            return Boolean.TRUE.equals(method.invoke(null, location));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // On Spigot there is one synchronous server thread; the caller is expected
            // to have entered through the main-thread fallback scheduler.
            return true;
        }
    }

    public static boolean isOwnedByCurrentRegion(Entity entity) {
        try {
            Method method = Bukkit.class.getMethod("isOwnedByCurrentRegion", Entity.class);
            return Boolean.TRUE.equals(method.invoke(null, entity));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return true;
        }
    }

    public static CompletableFuture<Boolean> teleport(Entity entity, Location destination) {
        // Folia requires asynchronous teleports when moving an entity between regions.
        // Paper and Spigot run this callback on their normal synchronous entity thread.
        if (isFolia()) {
            try {
                Method async = entity.getClass().getMethod("teleportAsync", Location.class);
                Object result = async.invoke(entity, destination);
                if (result instanceof CompletableFuture<?> future) {
                    return future.thenApply(Boolean.TRUE::equals);
                }
            } catch (ReflectiveOperationException | LinkageError failure) {
                return CompletableFuture.failedFuture(failure);
            }
        }
        try {
            return CompletableFuture.completedFuture(entity.teleport(destination));
        } catch (Exception | LinkageError failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    public static boolean isFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false,
                    SchedulerAdapter.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static Object scheduler(String methodName) {
        try {
            return Bukkit.class.getMethod(methodName).invoke(null);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    private static Object invoke(Object target, String methodName, Class<?>[] parameterTypes, Object... args) {
        try {
            Method method = target.getClass().getMethod(methodName, parameterTypes);
            return method.invoke(target, args);
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new IllegalStateException("Could not invoke scheduler method " + methodName, failure);
        }
    }

    private static TaskHandle wrap(Object task) {
        if (task == null) return NOOP;
        return () -> {
            try {
                task.getClass().getMethod("cancel").invoke(task);
            } catch (ReflectiveOperationException | LinkageError ignored) {
            }
        };
    }

    private static void safe(Runnable action) {
        try {
            action.run();
        } catch (Throwable failure) {
            Bukkit.getLogger().severe("McBots scheduled task failed: " + failure.getMessage());
            failure.printStackTrace();
        }
    }
}
