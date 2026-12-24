package com.example.nexora.domain

class FinancialOverflowException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

class CurrencyMismatchException(message: String) : RuntimeException(message)

sealed class NexoraError(val debugMessage: String) {
    data class DuplicateBarcode(val barcode: String) : NexoraError("Duplicate barcode: $barcode")
    data class DuplicateCode(val code: String) : NexoraError("Duplicate product code: $code")
    data class DuplicateTransaction(val requestId: String) : NexoraError("Duplicate request: $requestId")
    data class InsufficientStock(val productName: String, val availableMilli: Long, val requestedMilli: Long) :
        NexoraError("Insufficient stock for $productName")
    data class InvalidPaymentSplit(val expectedMinor: Long, val providedMinor: Long) :
        NexoraError("Split payment mismatch: expected $expectedMinor, got $providedMinor")
    data class CustomerRequiredForCredit(val dueMinor: Long) :
        NexoraError("Customer required for credit sale ($dueMinor)")
    data class CreditLimitExceeded(val limitMinor: Long, val projectedMinor: Long) :
        NexoraError("Credit limit exceeded")
    data class CurrencyMismatch(val expected: String, val actual: String) :
        NexoraError("Currency mismatch: $expected vs $actual")
    data class Overflow(val detail: String) : NexoraError(detail)
    data class Validation(val field: String, val detail: String) : NexoraError("$field: $detail")
    data class NotFound(val entity: String) : NexoraError("$entity not found")
    data class ReferencedRecord(val entity: String) : NexoraError("$entity is referenced by historical records")
    data class BackupCorrupted(val detail: String) : NexoraError(detail)
    data class PrinterError(val detail: String) : NexoraError(detail)
    data class StorageError(val detail: String) : NexoraError(detail)
}

sealed interface NexoraResult<out T> {
    data class Success<T>(val data: T) : NexoraResult<T>
    data class Failure(val error: NexoraError) : NexoraResult<Nothing>
}
