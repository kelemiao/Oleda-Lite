package cn.oleda.find.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

/**
 * Keeps EMF's custom player model from interpreting the locally flying player's
 * real riptide/gliding state while the GTA shot pins the visual model at takeoff.
 *
 * <p>EMF exposes a UUID-based vanilla-model lock that is shared by 2.x and 3.x.
 * The lock is toggled only when the pinned-render window starts or ends. It never
 * mutates player movement, packets, or the render state seen by other entities.</p>
 */
public final class EmfPinnedModelGuard {
	private static final String EMF_API = "traben.entity_model_features.EMFAnimationApi";
	private static final String EMF_ENTITY = "traben.entity_model_features.utils.EMFEntity";
	private static final String EMF_MANAGER = "traben.entity_model_features.EMFManager";
	private static final String EMF_RENDER_STATE =
			"traben.entity_model_features.models.animation.state.EMFEntityRenderState";
	private static final String EMF_MODEL_ROOT =
			"traben.entity_model_features.models.parts.EMFModelPartRoot";
	private static final boolean DEBUG = Boolean.getBoolean("oleda.emfDebug");

	private static Object lockedEntity;
	private static Object lockedPlayer;
	private static Method lockMethod;
	private static Method unlockMethod;
	private static Method entityOfMethod;
	private static Method resumeMethod;
	private static Method manualPlayerStateMethod;
	private static Method managerInstanceMethod;
	private static Field variationRootsField;
	private static Method typeStringMethod;
	private static Method doVariantCheckMethod;
	private static boolean bridgeUnavailable;
	private static boolean variantBridgeUnavailable;
	private static boolean failureReported;
	private static boolean waitForVisibleCamera;
	private static final EmfLandingLease LANDING_LEASE = new EmfLandingLease(10);

	private EmfPinnedModelGuard() {
	}

	public static void tick(Minecraft mc) {
		if (!FabricLoader.getInstance().isModLoaded("entity_model_features")) {
			release();
			return;
		}
		boolean playerPresent = mc != null && mc.player != null;
		boolean pinRequested = playerPresent
				&& cn.oleda.find.cinematic.FlightCameraDirector.shouldPinLocalPlayerModel();
		boolean flightActive = playerPresent
				&& cn.oleda.find.localflight.LocalFlightManager.isCompatibilityHoldActive();
		boolean stable = playerPresent && isStableForRelease(mc.player);
		boolean hadLease = LANDING_LEASE.held();
		boolean leaseHold = LANDING_LEASE.update(pinRequested, flightActive, playerPresent, stable);
		// EMF keeps its custom player model lazy while the local model is culled in
		// first person. Releasing the vanilla lock there can leave that lazy variant
		// unpublished until another unrelated state change. Keep the safe vanilla
		// presentation while first-person, then hand control back before the first
		// third-person frame where the player body is visible again.
		boolean firstPerson = isFirstPersonCamera(mc);
		if (shouldWaitForVisibleCamera(playerPresent, hadLease, leaseHold,
				pinRequested, flightActive, firstPerson)) {
			waitForVisibleCamera = true;
		}
		if (!playerPresent || pinRequested || flightActive || !firstPerson) {
			waitForVisibleCamera = false;
		}
		Object desiredPlayer = playerPresent
				&& (leaseHold || waitForVisibleCamera)
				? mc.player : null;
		boolean wasLocked = lockedEntity != null;
		sync(desiredPlayer);
		if (wasLocked && lockedEntity == null) {
			refreshCustomModel(mc);
			resumeCustomAnimations(mc);
			debug(mc, "release", pinRequested, flightActive, stable);
		} else if (DEBUG && lockedEntity != null && lockedPlayer != desiredPlayer) {
			debug(mc, "lock", pinRequested, flightActive, stable);
		}
	}

	public static void release() {
		boolean wasLocked = lockedEntity != null;
		for (int attempt = 0; attempt < 3 && lockedEntity != null; attempt++) {
			sync(null);
		}
		lockedPlayer = null;
		LANDING_LEASE.reset();
		waitForVisibleCamera = false;
		if (wasLocked) {
			Minecraft mc = Minecraft.getInstance();
			resumeCustomAnimations(mc);
			debug(mc, "world-release", false, false, false);
		}
	}

	static boolean shouldPinModel(boolean pinRequested, boolean localPlayerPresent) {
		return pinRequested && localPlayerPresent;
	}

	static boolean shouldWaitForVisibleCamera(
			boolean playerPresent,
			boolean hadLease,
			boolean leaseHold,
			boolean pinRequested,
			boolean flightActive,
			boolean firstPerson) {
		return playerPresent && hadLease && !leaseHold
				&& !pinRequested && !flightActive && firstPerson;
	}

	private static boolean isStableForRelease(net.minecraft.client.player.LocalPlayer player) {
		return EmfLandingLease.isStableForRelease(
				player.onGround(), player.isFallFlying(), player.isAutoSpinAttack(),
				player.isUsingItem(), player.isInWater());
	}

	static boolean isFirstPersonCamera(Minecraft mc) {
		return mc != null && mc.options != null && mc.options.getCameraType().isFirstPerson();
	}

	static Object transition(Object locked, Object desired, Operation unlock, Operation lock) {
		if (locked == desired) return locked;
		if (locked != null && !unlock.apply(locked)) return locked;
		if (desired == null) return null;
		return lock.apply(desired) ? desired : null;
	}

	private static void sync(Object desiredPlayer) {
		if (desiredPlayer != null && desiredPlayer == lockedPlayer) return;
		if (desiredPlayer == null && lockedEntity == null) return;
		if (!ensureBridge()) return;

		Object desired = desiredPlayer == null
				? null
				: invokeResolve(entityOfMethod, desiredPlayer);
		if (desiredPlayer != null && desired == null) return;

		Object next = transition(lockedEntity, desired, EmfPinnedModelGuard::invokeUnlock,
				EmfPinnedModelGuard::invokeLock);
		lockedEntity = next;
		// On a failed transition keep the player marker empty so the next tick retries.
		lockedPlayer = next == desired ? desiredPlayer : null;
	}

	private static boolean ensureBridge() {
		if (lockMethod != null && unlockMethod != null && entityOfMethod != null) return true;
		if (bridgeUnavailable) return false;
		try {
			ClassLoader loader = Thread.currentThread().getContextClassLoader();
			Class<?> api = Class.forName(EMF_API, false, loader);
			Class<?> entityType = Class.forName(EMF_ENTITY, false, loader);
			lockMethod = api.getMethod("lockEntityToVanillaModel", entityType);
			unlockMethod = api.getMethod("unlockEntityToVanillaModel", entityType);
			entityOfMethod = api.getMethod("emfEntityOf", net.minecraft.world.entity.Entity.class);
			try {
				resumeMethod = api.getMethod("resumeAllCustomAnimationsForEntity", entityType);
			} catch (NoSuchMethodException ignored) {
				// EMF 2.x only has the model lock. The lock itself remains fully functional.
			}
			return true;
		} catch (ReflectiveOperationException | LinkageError error) {
			bridgeUnavailable = true;
			reportFailure(error);
			return false;
		}
	}

	private static boolean ensureVariantBridge() {
		if (manualPlayerStateMethod != null && managerInstanceMethod != null
				&& variationRootsField != null && typeStringMethod != null
				&& doVariantCheckMethod != null) {
			return true;
		}
		if (variantBridgeUnavailable) return false;
		try {
			ClassLoader loader = Thread.currentThread().getContextClassLoader();
			Class<?> managerType = Class.forName(EMF_MANAGER, false, loader);
			Class<?> renderStateType = Class.forName(EMF_RENDER_STATE, false, loader);
			Class<?> rootType = Class.forName(EMF_MODEL_ROOT, false, loader);
			manualPlayerStateMethod = renderStateType.getMethod("manualPlayerState");
			managerInstanceMethod = managerType.getMethod("getInstance");
			variationRootsField = managerType.getField("rootPartsPerEntityTypeForVariation");
			typeStringMethod = renderStateType.getMethod("typeString");
			doVariantCheckMethod = rootType.getMethod("doVariantCheck", renderStateType);
			return true;
		} catch (ReflectiveOperationException | LinkageError error) {
			variantBridgeUnavailable = true;
			reportFailure(error);
			return false;
		}
	}

	private static boolean invokeLock(Object entity) {
		return invoke(lockMethod, entity);
	}

	private static boolean invokeUnlock(Object entity) {
		return invoke(unlockMethod, entity);
	}

	static Object invokeResolve(Method method, Object entity) {
		if (method == null || entity == null) return null;
		try {
			return method.invoke(null, entity);
		} catch (ReflectiveOperationException | LinkageError error) {
			reportFailure(error);
			return null;
		}
	}

	static boolean invoke(Method method, Object entity) {
		if (method == null || entity == null) return false;
		try {
			Object result = method.invoke(null, entity);
			return method.getReturnType() != boolean.class || Boolean.TRUE.equals(result);
		} catch (ReflectiveOperationException | LinkageError error) {
			reportFailure(error);
			return false;
		}
	}

	private static boolean invoke(Method method, Object receiver, Object argument) {
		if (method == null || receiver == null) return false;
		try {
			Object result = method.invoke(receiver, argument);
			return method.getReturnType() != boolean.class || Boolean.TRUE.equals(result);
		} catch (ReflectiveOperationException | LinkageError error) {
			reportFailure(error);
			return false;
		}
	}

	private static Object invokeStatic(Method method) {
		if (method == null) return null;
		try {
			return method.invoke(null);
		} catch (ReflectiveOperationException | LinkageError error) {
			reportFailure(error);
			return null;
		}
	}

	private static Object invokeNoArg(Object receiver, Method method) {
		if (receiver == null || method == null) return null;
		try {
			return method.invoke(receiver);
		} catch (ReflectiveOperationException | LinkageError error) {
			reportFailure(error);
			return null;
		}
	}

	static boolean refreshVariantRoots(Object state, Iterable<?> roots, VariantRefresh refresh) {
		if (state == null || roots == null || refresh == null) return false;
		boolean refreshed = false;
		for (Object root : roots) {
			if (root != null) refreshed |= refresh.apply(root, state);
		}
		return refreshed;
	}

	/**
	 * Removing EMF's vanilla UUID only permits a later variant scan; it does not
	 * republish roots already left on variant 0. Force that scan before the first
	 * visible third-person frame so the custom player model cannot stay vanished.
	 */
	private static void refreshCustomModel(Minecraft mc) {
		if (mc == null || mc.player == null || !ensureVariantBridge()) return;
		Object state = invokeStatic(manualPlayerStateMethod);
		if (state == null) return;
		Object manager = invokeStatic(managerInstanceMethod);
		if (manager == null) return;
		try {
			Object rootsByType = variationRootsField.get(manager);
			if (!(rootsByType instanceof Map<?, ?> rootsByTypeMap)) return;
			Object type = invokeNoArg(state, typeStringMethod);
			Object roots = rootsByTypeMap.get(type);
			if (roots instanceof Iterable<?> iterable) {
				refreshVariantRoots(state, iterable,
						(root, renderState) -> invoke(doVariantCheckMethod, root, renderState));
			}
		} catch (IllegalAccessException | LinkageError error) {
			reportFailure(error);
		}
	}

	private static void resumeCustomAnimations(Minecraft mc) {
		if (resumeMethod == null || mc == null || mc.player == null) return;
		Object entity = invokeResolve(entityOfMethod, mc.player);
		if (entity != null) {
			invoke(resumeMethod, entity);
		}
	}

	private static void debug(Minecraft mc,
			String event, boolean pin, boolean flight, boolean stable) {
		if (!DEBUG || mc == null || mc.player == null) return;
		var p = mc.player;
		System.out.println("[Oleda][emf] " + event
				+ " pin=" + pin
				+ " flight=" + flight
				+ " lease=" + LANDING_LEASE.held()
				+ " stable=" + stable
				+ " firstPerson=" + isFirstPersonCamera(mc)
				+ " onGround=" + p.onGround()
				+ " fallFlying=" + p.isFallFlying()
				+ " spin=" + p.isAutoSpinAttack()
				+ " using=" + p.isUsingItem()
				+ " inWater=" + p.isInWater()
				+ " locked=" + (lockedEntity != null));
	}

	private static void reportFailure(Throwable error) {
		if (failureReported) return;
		failureReported = true;
		System.err.println("[Oleda] EMF 固定镜头模型隔离不可用；不影响飞行与镜头: " + error);
	}

	@FunctionalInterface
	interface Operation {
		boolean apply(Object target);
	}

	@FunctionalInterface
	interface VariantRefresh {
		boolean apply(Object root, Object renderState);
	}
}
