package cn.oleda.find.compat;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmfPinnedModelGuardTest {

	@Test
	void locksOnlyWhenTheLocalPlayerModelIsPinned() {
		assertFalse(EmfPinnedModelGuard.shouldPinModel(false, true));
		assertFalse(EmfPinnedModelGuard.shouldPinModel(true, false));
		assertTrue(EmfPinnedModelGuard.shouldPinModel(true, true));
	}

	@Test
	void lockAndUnlockAreIdempotentAndFollowPlayerChanges() {
		Object first = new Object();
		Object second = new Object();
		List<Object> events = new ArrayList<>();

		Object locked = EmfPinnedModelGuard.transition(null, null,
				value -> events.add("unlock:" + value), value -> events.add("lock:" + value));
		assertSame(null, locked);
		assertTrue(events.isEmpty());

		locked = EmfPinnedModelGuard.transition(locked, first,
				value -> events.add("unlock:" + value), value -> events.add("lock:" + value));
		assertSame(first, locked);

		locked = EmfPinnedModelGuard.transition(locked, first,
				value -> events.add("unlock:" + value), value -> events.add("lock:" + value));
		assertSame(first, locked);
		assertEquals(1, events.size());

		locked = EmfPinnedModelGuard.transition(locked, second,
				value -> events.add("unlock:" + value), value -> events.add("lock:" + value));
		assertSame(second, locked);
		assertEquals(3, events.size());
		assertEquals("unlock:" + first, events.get(1));
		assertEquals("lock:" + second, events.get(2));

		locked = EmfPinnedModelGuard.transition(locked, null,
				value -> events.add("unlock:" + value), value -> events.add("lock:" + value));
		assertSame(null, locked);
		assertEquals(4, events.size());
		assertEquals("unlock:" + second, events.get(3));
	}

	@Test
	void failedUnlockKeepsTheOldLockForTheNextTick() {
		Object first = new Object();
		Object second = new Object();
		List<Object> events = new ArrayList<>();

		Object locked = EmfPinnedModelGuard.transition(first, second,
				value -> {
					events.add("unlock:" + value);
					return false;
				},
				value -> {
					events.add("lock:" + value);
					return true;
				});
		assertSame(first, locked);
		assertEquals(List.of("unlock:" + first), events);

		locked = EmfPinnedModelGuard.transition(locked, second,
				value -> {
					events.add("unlock:" + value);
					return true;
				},
				value -> {
					events.add("lock:" + value);
					return true;
				});
		assertSame(second, locked);
		assertEquals(List.of("unlock:" + first, "unlock:" + first, "lock:" + second), events);
	}

	@Test
	void failedLockDoesNotLeaveAStaleLockState() {
		Object first = new Object();
		Object second = new Object();
		List<Object> events = new ArrayList<>();

		Object locked = EmfPinnedModelGuard.transition(first, second,
				value -> {
					events.add("unlock:" + value);
					return true;
				},
				value -> {
					events.add("lock:" + value);
					return false;
				});
		assertSame(null, locked);
		assertEquals(List.of("unlock:" + first, "lock:" + second), events);

		locked = EmfPinnedModelGuard.transition(locked, second,
				value -> {
					events.add("unlock:" + value);
					return true;
				},
				value -> {
					events.add("lock:" + value);
					return true;
				});
		assertSame(second, locked);
		assertEquals(List.of("unlock:" + first, "lock:" + second, "lock:" + second), events);
	}

	@Test
	void emfBooleanResultsAreTreatedAsCommitStatus() throws Exception {
		Method accepted = TestApi.class.getMethod("accepted", Object.class);
		Method rejected = TestApi.class.getMethod("rejected", Object.class);

		assertTrue(EmfPinnedModelGuard.invoke(accepted, new Object()));
		assertFalse(EmfPinnedModelGuard.invoke(rejected, new Object()));
	}

	@Test
	void locksUseTheEmfEntityReturnedByTheApi() throws Exception {
		Object player = new Object();
		Method resolve = TestApi.class.getMethod("resolve", Object.class);

		Object result = EmfPinnedModelGuard.invokeResolve(resolve, player);
		assertSame(TestApi.WRAPPED, result);
	}

	@Test
	void clientTickOwnsTheGuardLifecycle() throws Exception {
		String entrypoint = Files.readString(
				Path.of("src/main/java/cn/oleda/find/OledaFind.java"),
				StandardCharsets.UTF_8);
		assertTrue(entrypoint.contains("cn.oleda.find.compat.EmfPinnedModelGuard.tick(mc);"));
		assertTrue(entrypoint.contains("cn.oleda.find.compat.EmfPinnedModelGuard.release()"));
	}

	@Test
	void releaseRefreshesEveryKnownEmfPlayerModelRoot() throws Exception {
		String guard = Files.readString(
				Path.of("src/main/java/cn/oleda/find/compat/EmfPinnedModelGuard.java"),
				StandardCharsets.UTF_8);
		assertTrue(guard.contains("refreshCustomModel(mc);"));
		assertTrue(guard.contains("manualPlayerState"));
		assertTrue(guard.contains("rootPartsPerEntityTypeForVariation"));
		assertTrue(guard.contains("doVariantCheck"));

		Object state = new Object();
		Object firstRoot = new Object();
		Object secondRoot = new Object();
		List<Object> refreshed = new ArrayList<>();
		assertTrue(EmfPinnedModelGuard.refreshVariantRoots(state,
				List.of(firstRoot, secondRoot),
				(root, renderState) -> {
					assertSame(state, renderState);
					refreshed.add(root);
					return true;
				}));
		assertEquals(List.of(firstRoot, secondRoot), refreshed);
	}

	static final class TestApi {
		public static boolean accepted(Object ignored) {
			return true;
		}

		public static boolean rejected(Object ignored) {
			return false;
		}

		static final Object WRAPPED = new Object();

		public static Object resolve(Object ignored) {
			return WRAPPED;
		}
	}
}
