package com.nexora.pos.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.util.UUID

interface Clock {
    fun nowEpochMs(): Long
}

object SystemClock : Clock {
    override fun nowEpochMs(): Long = System.currentTimeMillis()
}

interface IdGenerator {
    fun nextId(): String
}

object UuidGenerator : IdGenerator {
    override fun nextId(): String = UUID.randomUUID().toString()
}

interface DispatcherProvider {
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
    val main: CoroutineDispatcher
}

object DefaultDispatcherProvider : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher = Dispatchers.Main
}

sealed interface NexoraResult<out T> {
    data class Success<T>(val value: T) : NexoraResult<T>
    data class Failure(val error: NexoraError) : NexoraResult<Nothing>
}

inline fun <T, R> NexoraResult<T>.map(transform: (T) -> R): NexoraResult<R> = when (this) {
    is NexoraResult.Success -> NexoraResult.Success(transform(value))
    is NexoraResult.Failure -> this
}

enum class IdentifierKind { SKU, BARCODE, NAME, REQUEST_ID }
enum class CreditViolationReason { CUSTOMER_REQUIRED, LIMIT_EXCEEDED }
enum class BackupFailureReason {
    CORRUPT_ARCHIVE,
    CHECKSUM_FAIL,
    UNSUPPORTED_VERSION,
    UNSAFE_PATH,
    SCALE_CONFLICT,
    IO_ERROR
}
enum class HardwareDevice { PRINTER, BLUETOOTH, STORAGE }

sealed interface NexoraError {
    val code: String
    val safeDetail: String

    data class ValidationError(val field: String, val rule: String) : NexoraError {
        override val code: String = "VALIDATION"
        override val safeDetail: String = "$field:$rule"
    }

    data class DuplicateIdentifier(val kind: IdentifierKind, val value: String) : NexoraError {
        override val code: String = "DUPLICATE_${kind.name}"
        override val safeDetail: String = "${kind.name}:$value"
    }

    data class InsufficientStock(
        val productName: String,
        val availableMilli: Long,
        val requestedMilli: Long
    ) : NexoraError {
        override val code: String = "INSUFFICIENT_STOCK"
        override val safeDetail: String = "$productName($availableMilli<$requestedMilli)"
    }

    data class CreditPolicyViolation(val reason: CreditViolationReason) : NexoraError {
        override val code: String = "CREDIT_${reason.name}"
        override val safeDetail: String = reason.name
    }

    data class PaymentAllocationMismatch(
        val expectedMinor: Long,
        val allocatedMinor: Long
    ) : NexoraError {
        override val code: String = "ALLOCATION_MISMATCH"
        override val safeDetail: String = "expected=$expectedMinor,allocated=$allocatedMinor"
    }

    data class CurrencyMismatch(val expected: String, val actual: String) : NexoraError {
        override val code: String = "CURRENCY_MISMATCH"
        override val safeDetail: String = "$expected!=$actual"
    }

    data class ArithmeticOverflow(val operation: String) : NexoraError {
        override val code: String = "ARITHMETIC_OVERFLOW"
        override val safeDetail: String = operation
    }

    data class ReferentialIntegrityViolation(val entity: String) : NexoraError {
        override val code: String = "FK_RESTRICT"
        override val safeDetail: String = entity
    }

    data class DatabaseFailure(val sqlCode: String, override val safeDetail: String) : NexoraError {
        override val code: String = "DB_$sqlCode"
    }

    data class BackupValidationError(
        val reason: BackupFailureReason,
        override val safeDetail: String
    ) : NexoraError {
        override val code: String = "BACKUP_${reason.name}"
    }

    data class HardwareError(
        val device: HardwareDevice,
        override val safeDetail: String
    ) : NexoraError {
        override val code: String = "HW_${device.name}"
    }

    data class PermissionDenied(val capability: String) : NexoraError {
        override val code: String = "PERM_DENIED"
        override val safeDetail: String = capability
    }

    data class NotFound(val entity: String) : NexoraError {
        override val code: String = "NOT_FOUND"
        override val safeDetail: String = entity
    }
}
