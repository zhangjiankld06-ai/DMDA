package com.example.equipment.recognition.repository;

import com.example.equipment.recognition.entity.RecognitionResult;
import jakarta.persistence.Column;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Lock;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class RecognitionPersistenceContractTest {

    @Test
    void confirmLookupDeclaresPessimisticWriteLock() {
        Method lockedLookup = Arrays.stream(RecognitionResultRepository.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("findByIdForUpdate"))
                .findFirst()
                .orElse(null);

        assertNotNull(lockedLookup);
        Lock lock = lockedLookup.getAnnotation(Lock.class);
        assertNotNull(lock);
        assertEquals(LockModeType.PESSIMISTIC_WRITE, lock.value());
    }

    @Test
    void reviewJsonUsesMediumTextForLargeMultiRowReviews() throws Exception {
        Column column = RecognitionResult.class.getDeclaredField("reviewJson")
                .getAnnotation(Column.class);

        assertNotNull(column);
        assertEquals("MEDIUMTEXT", column.columnDefinition());
    }
}
