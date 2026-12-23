package looksee.angelll.com.models

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class BusinessLandmarksViewModelTest {
    @Test
    fun cachedAndFetchedLandmarksRemainSorted(): Unit = runBlocking {
        val cache = InMemoryBusinessLandmarkCache(
            listOf(BusinessLandmark(landmarkId = "z", label = "Zoo")),
        )
        val dataSource = BusinessLandmarkDataSource {
            BusinessLandmarkListResponse(
                items = listOf(
                    BusinessLandmark(landmarkId = "b", label = "bridge"),
                    BusinessLandmark(landmarkId = "a", label = "Archive"),
                ),
                count = 2,
            )
        }
        val viewModel = BusinessLandmarksViewModel(dataSource, cache)

        viewModel.loadLandmarks()

        assertEquals(listOf("Archive", "bridge"), viewModel.landmarks.value.map { it.label })
        assertEquals(viewModel.landmarks.value, cache.read())
    }

    @Test
    fun replaceAndRemoveUpdateTheCachedCollection() {
        val original = BusinessLandmark(landmarkId = "l1", label = "Clock")
        val cache = InMemoryBusinessLandmarkCache(listOf(original))
        val viewModel = BusinessLandmarksViewModel(
            BusinessLandmarkDataSource { BusinessLandmarkListResponse() },
            cache,
        )

        viewModel.replaceLandmark(original.copy(shortDescription = "Updated"))
        assertEquals("Updated", cache.read().single().shortDescription)

        viewModel.removeLandmark("l1")
        assertEquals(emptyList<BusinessLandmark>(), cache.read())
    }

    @Test
    fun transientBackgroundRefreshFailureIsSuppressedWhenCachedDataExists(): Unit = runBlocking {
        val cached = listOf(BusinessLandmark(landmarkId = "l1", label = "Clock"))
        val cache = InMemoryBusinessLandmarkCache(cached)
        val viewModel = BusinessLandmarksViewModel(
            BusinessLandmarkDataSource { throw IOException("offline") },
            cache,
        )

        viewModel.loadLandmarks(manual = false)
        assertNull(viewModel.refreshError.value)

        viewModel.loadLandmarks(manual = true)
        assertTrue(viewModel.refreshError.value?.contains("[LIST-") == true)
        assertTrue(viewModel.refreshError.value?.contains("Load landmarks") == true)
        assertTrue(viewModel.refreshErrorAutoDismiss.value)
    }

    @Test
    fun dismissDuplicateWarningOptimisticallyUpdatesAndRollsBackOnError(): Unit = runBlocking {
        val item = BusinessLandmark(
            landmarkId = "l1",
            label = "Guitar",
            duplicateWarningLandmarkId = "l0",
            duplicateWarningLabel = "Coco Guitar",
            duplicateWarningDismissed = false,
        )
        val cache = InMemoryBusinessLandmarkCache(listOf(item))
        val failingSource = object : BusinessLandmarkDataSource {
            override suspend fun fetchBusinessLandmarks() = BusinessLandmarkListResponse(listOf(item), 1)
            override suspend fun dismissDuplicateWarning(landmarkId: String): BusinessLandmark {
                throw IOException("network error")
            }
        }
        val viewModel = BusinessLandmarksViewModel(failingSource, cache)

        viewModel.dismissDuplicateWarning(item)
        assertTrue(viewModel.landmarks.value.single().hasActiveDuplicateWarning)
        assertEquals("network error", viewModel.errorMessage.value)

        val okSource = object : BusinessLandmarkDataSource {
            override suspend fun fetchBusinessLandmarks() = BusinessLandmarkListResponse(listOf(item), 1)
            override suspend fun dismissDuplicateWarning(landmarkId: String): BusinessLandmark =
                item.copy(duplicateWarningDismissed = true)
        }
        val okVm = BusinessLandmarksViewModel(okSource, InMemoryBusinessLandmarkCache(listOf(item)))
        okVm.dismissDuplicateWarning(item)
        assertFalse(okVm.landmarks.value.single().hasActiveDuplicateWarning)
    }
}
