package com.example.nexora.ui.state

import com.example.nexora.data.db.PriceTier
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.ProductUnitEntity
import com.example.nexora.domain.MoneyEngine
import java.util.UUID

data class CartLine(
    val key: String = UUID.randomUUID().toString(),
    val product: ProductEntity,
    val unitName: String,
    val conversionFactorMilli: Long = MoneyEngine.QTY_SCALE,
    val qtyMilli: Long = MoneyEngine.QTY_SCALE,
    val unitPriceMinor: Long,
    val lineDiscountMinor: Long = 0L,
    val priceTier: String = PriceTier.RETAIL
) {
    val lineGrossMinor: Long
        get() = MoneyEngine.lineGrossMinor(unitPriceMinor, qtyMilli)

    val lineNetMinor: Long
        get() = MoneyEngine.subtractExact(
            lineGrossMinor,
            lineDiscountMinor.coerceIn(0L, lineGrossMinor)
        )

    val baseQtyMilli: Long
        get() = MoneyEngine.mulDivHalfUp(qtyMilli, conversionFactorMilli, MoneyEngine.QTY_SCALE)

    companion object {
        fun fromProduct(
            product: ProductEntity,
            tier: String,
            unit: ProductUnitEntity? = null
        ): CartLine {
            val price = if (unit != null) {
                if (tier == PriceTier.WHOLESALE) unit.wholesalePriceMinor else unit.retailPriceMinor
            } else {
                if (tier == PriceTier.WHOLESALE) product.wholesalePriceMinor else product.retailPriceMinor
            }
            return CartLine(
                key = "${product.id}_${unit?.id ?: "base"}",
                product = product,
                unitName = unit?.unitName ?: product.baseUnitName,
                conversionFactorMilli = unit?.conversionFactorMilli ?: MoneyEngine.QTY_SCALE,
                qtyMilli = MoneyEngine.QTY_SCALE,
                unitPriceMinor = price,
                priceTier = tier
            )
        }
    }
}
