package com.example.domain.engine

import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.UnitType

data class ResolvedUnitRate(
  val ratePaise: Long,
  val unitType: UnitType,
  val sourceKind: PricingSourceKind,
  val piecesPerBoxUsed: Int? = null,
  val boxesPerCartonUsed: Int? = null,
  val derivedPieceEquivalentPaise: Long? = null
)

/**
 * Resolved Piece / Box / Carton schedule for a Product (customer selling or supplier purchase).
 */
data class ResolvedUnitSchedule(
  val piece: ResolvedUnitRate,
  val box: ResolvedUnitRate,
  val carton: ResolvedUnitRate
)

object PricingResolutionEngine {

  /**
   * Resolves Customer Selling Rate for PIECE, BOX, or CARTON:
   * - PIECE:  Customer custom piece price (if non-null) -> Product default selling piece price.
   * - BOX:    1. Customer custom box price (if non-null)
   *           2. Customer custom piece price * piecesPerBox (if custom piece price is non-null)
   *           3. Product default selling box price (if non-null)
   *           4. Product default selling piece price * piecesPerBox
   * - CARTON: Strictly derived as (Effective Box Price) * boxesPerCarton. No independent Carton rate exists.
   *
   * Note: null = unconfigured; 0L = valid explicit zero price; negative values are rejected.
   */
  fun resolveCustomerUnitPrice(
    product: Product,
    productUnit: ProductUnit?,
    customerPrice: CustomerProductPrice?,
    unitType: UnitType
  ): ResolvedUnitRate {
    require(product.defaultSellingPricePaise >= 0L) {
      "Product default selling price cannot be negative: ${product.defaultSellingPricePaise}"
    }
    if (product.defaultSellingPricePerBoxPaise != null) {
      require(product.defaultSellingPricePerBoxPaise >= 0L) {
        "Product default selling box price cannot be negative: ${product.defaultSellingPricePerBoxPaise}"
      }
    }
    if (customerPrice?.customSellingPricePaise != null) {
      require(customerPrice.customSellingPricePaise >= 0L) {
        "Customer custom selling piece price cannot be negative: ${customerPrice.customSellingPricePaise}"
      }
    }
    if (customerPrice?.customSellingPricePerBoxPaise != null) {
      require(customerPrice.customSellingPricePerBoxPaise >= 0L) {
        "Customer custom selling box price cannot be negative: ${customerPrice.customSellingPricePerBoxPaise}"
      }
    }

    return when (unitType) {
      UnitType.PIECE -> {
        val customPiece = customerPrice?.customSellingPricePaise
        if (customPiece != null) {
          ResolvedUnitRate(
            ratePaise = customPiece,
            unitType = UnitType.PIECE,
            sourceKind = PricingSourceKind.CUSTOMER_PIECE_OVERRIDE,
            derivedPieceEquivalentPaise = customPiece
          )
        } else {
          ResolvedUnitRate(
            ratePaise = product.defaultSellingPricePaise,
            unitType = UnitType.PIECE,
            sourceKind = PricingSourceKind.PRODUCT_DEFAULT_PIECE,
            derivedPieceEquivalentPaise = product.defaultSellingPricePaise
          )
        }
      }

      UnitType.BOX -> {
        val customBox = customerPrice?.customSellingPricePerBoxPaise
        val customPiece = customerPrice?.customSellingPricePaise
        when {
          customBox != null -> {
            ResolvedUnitRate(
              ratePaise = customBox,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.CUSTOMER_BOX_OVERRIDE,
              piecesPerBoxUsed = productUnit?.piecesPerBox
            )
          }
          customPiece != null -> {
            val unit = requireNotNull(productUnit) {
              "Product unit conversion (piecesPerBox) is required to derive Box selling price for '${product.name}'."
            }
            require(unit.piecesPerBox > 0) {
              "piecesPerBox must be positive for '${product.name}' (got ${unit.piecesPerBox})."
            }
            val derivedBox = safeMultiply(customPiece, unit.piecesPerBox.toLong(), "Box selling price")
            ResolvedUnitRate(
              ratePaise = derivedBox,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.CUSTOMER_PIECE_DERIVED_BOX,
              piecesPerBoxUsed = unit.piecesPerBox,
              derivedPieceEquivalentPaise = customPiece
            )
          }
          product.defaultSellingPricePerBoxPaise != null -> {
            ResolvedUnitRate(
              ratePaise = product.defaultSellingPricePerBoxPaise,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX,
              piecesPerBoxUsed = productUnit?.piecesPerBox
            )
          }
          else -> {
            val unit = requireNotNull(productUnit) {
              "Product unit conversion (piecesPerBox) is required to derive Box selling price for '${product.name}'."
            }
            require(unit.piecesPerBox > 0) {
              "piecesPerBox must be positive for '${product.name}' (got ${unit.piecesPerBox})."
            }
            val derivedBox = safeMultiply(product.defaultSellingPricePaise, unit.piecesPerBox.toLong(), "Box selling price")
            ResolvedUnitRate(
              ratePaise = derivedBox,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.PRODUCT_PIECE_DERIVED_BOX,
              piecesPerBoxUsed = unit.piecesPerBox,
              derivedPieceEquivalentPaise = product.defaultSellingPricePaise
            )
          }
        }
      }

      UnitType.CARTON -> {
        val unit = requireNotNull(productUnit) {
          "Product unit conversion (piecesPerBox & boxesPerCarton) is required to derive Carton selling price for '${product.name}'."
        }
        require(unit.piecesPerBox > 0 && unit.boxesPerCarton > 0) {
          "Invalid pack conversion ratios for '${product.name}': piecesPerBox=${unit.piecesPerBox}, boxesPerCarton=${unit.boxesPerCarton}"
        }
        val effectiveBox = resolveCustomerUnitPrice(product, productUnit, customerPrice, UnitType.BOX)
        val derivedCarton = safeMultiply(effectiveBox.ratePaise, unit.boxesPerCarton.toLong(), "Carton selling price")
        ResolvedUnitRate(
          ratePaise = derivedCarton,
          unitType = UnitType.CARTON,
          sourceKind = PricingSourceKind.CARTON_DERIVED_FROM_BOX,
          piecesPerBoxUsed = unit.piecesPerBox,
          boxesPerCartonUsed = unit.boxesPerCarton
        )
      }
    }
  }

  /**
   * Resolves Customer Piece, Box, and Carton prices together using [resolveCustomerUnitPrice].
   */
  fun resolveCustomerSchedule(
    product: Product,
    productUnit: ProductUnit,
    customerPrice: CustomerProductPrice? = null
  ): ResolvedUnitSchedule {
    return ResolvedUnitSchedule(
      piece = resolveCustomerUnitPrice(product, productUnit, customerPrice, UnitType.PIECE),
      box = resolveCustomerUnitPrice(product, productUnit, customerPrice, UnitType.BOX),
      carton = resolveCustomerUnitPrice(product, productUnit, customerPrice, UnitType.CARTON)
    )
  }

  /**
   * Resolves Supplier Purchase Cost for PIECE, BOX, or CARTON:
   * - PIECE:  ProductSupplier piece cost (if non-null) -> Product default purchase piece price.
   * - BOX:    1. ProductSupplier box cost (if non-null)
   *           2. ProductSupplier piece cost * piecesPerBox (if supplier piece cost is non-null)
   *           3. Product default purchase box price (if non-null)
   *           4. Product default purchase piece price * piecesPerBox
   * - CARTON: Strictly derived as (Effective Box Cost) * boxesPerCarton. No independent Carton cost exists.
   *
   * Note: null = unconfigured; 0L = valid explicit zero cost; negative values are rejected.
   */
  fun resolveSupplierUnitCost(
    product: Product,
    productUnit: ProductUnit?,
    supplierMapping: ProductSupplier?,
    unitType: UnitType
  ): ResolvedUnitRate {
    require(product.defaultPurchasePricePaise >= 0L) {
      "Product default purchase price cannot be negative: ${product.defaultPurchasePricePaise}"
    }
    if (product.defaultPurchasePricePerBoxPaise != null) {
      require(product.defaultPurchasePricePerBoxPaise >= 0L) {
        "Product default purchase box price cannot be negative: ${product.defaultPurchasePricePerBoxPaise}"
      }
    }
    if (supplierMapping?.purchaseCostPaise != null) {
      require(supplierMapping.purchaseCostPaise >= 0L) {
        "Supplier purchase piece cost cannot be negative: ${supplierMapping.purchaseCostPaise}"
      }
    }
    if (supplierMapping?.purchaseCostPerBoxPaise != null) {
      require(supplierMapping.purchaseCostPerBoxPaise >= 0L) {
        "Supplier purchase box cost cannot be negative: ${supplierMapping.purchaseCostPerBoxPaise}"
      }
    }

    return when (unitType) {
      UnitType.PIECE -> {
        val supplierPiece = supplierMapping?.purchaseCostPaise
        if (supplierPiece != null) {
          ResolvedUnitRate(
            ratePaise = supplierPiece,
            unitType = UnitType.PIECE,
            sourceKind = PricingSourceKind.SUPPLIER_PIECE_OVERRIDE,
            derivedPieceEquivalentPaise = supplierPiece
          )
        } else {
          ResolvedUnitRate(
            ratePaise = product.defaultPurchasePricePaise,
            unitType = UnitType.PIECE,
            sourceKind = PricingSourceKind.PRODUCT_DEFAULT_PIECE,
            derivedPieceEquivalentPaise = product.defaultPurchasePricePaise
          )
        }
      }

      UnitType.BOX -> {
        val supplierBox = supplierMapping?.purchaseCostPerBoxPaise
        val supplierPiece = supplierMapping?.purchaseCostPaise
        when {
          supplierBox != null -> {
            ResolvedUnitRate(
              ratePaise = supplierBox,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.SUPPLIER_BOX_OVERRIDE,
              piecesPerBoxUsed = productUnit?.piecesPerBox
            )
          }
          supplierPiece != null -> {
            val unit = requireNotNull(productUnit) {
              "Product unit conversion (piecesPerBox) is required to derive Box purchase cost for '${product.name}'."
            }
            require(unit.piecesPerBox > 0) {
              "piecesPerBox must be positive for '${product.name}' (got ${unit.piecesPerBox})."
            }
            val derivedBox = safeMultiply(supplierPiece, unit.piecesPerBox.toLong(), "Box purchase cost")
            ResolvedUnitRate(
              ratePaise = derivedBox,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.SUPPLIER_PIECE_DERIVED_BOX,
              piecesPerBoxUsed = unit.piecesPerBox,
              derivedPieceEquivalentPaise = supplierPiece
            )
          }
          product.defaultPurchasePricePerBoxPaise != null -> {
            ResolvedUnitRate(
              ratePaise = product.defaultPurchasePricePerBoxPaise,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX,
              piecesPerBoxUsed = productUnit?.piecesPerBox
            )
          }
          else -> {
            val unit = requireNotNull(productUnit) {
              "Product unit conversion (piecesPerBox) is required to derive Box purchase cost for '${product.name}'."
            }
            require(unit.piecesPerBox > 0) {
              "piecesPerBox must be positive for '${product.name}' (got ${unit.piecesPerBox})."
            }
            val derivedBox = safeMultiply(product.defaultPurchasePricePaise, unit.piecesPerBox.toLong(), "Box purchase cost")
            ResolvedUnitRate(
              ratePaise = derivedBox,
              unitType = UnitType.BOX,
              sourceKind = PricingSourceKind.PRODUCT_PIECE_DERIVED_BOX,
              piecesPerBoxUsed = unit.piecesPerBox,
              derivedPieceEquivalentPaise = product.defaultPurchasePricePaise
            )
          }
        }
      }

      UnitType.CARTON -> {
        val unit = requireNotNull(productUnit) {
          "Product unit conversion (piecesPerBox & boxesPerCarton) is required to derive Carton purchase cost for '${product.name}'."
        }
        require(unit.piecesPerBox > 0 && unit.boxesPerCarton > 0) {
          "Invalid pack conversion ratios for '${product.name}': piecesPerBox=${unit.piecesPerBox}, boxesPerCarton=${unit.boxesPerCarton}"
        }
        val effectiveBox = resolveSupplierUnitCost(product, productUnit, supplierMapping, UnitType.BOX)
        val derivedCarton = safeMultiply(effectiveBox.ratePaise, unit.boxesPerCarton.toLong(), "Carton purchase cost")
        ResolvedUnitRate(
          ratePaise = derivedCarton,
          unitType = UnitType.CARTON,
          sourceKind = PricingSourceKind.CARTON_DERIVED_FROM_BOX,
          piecesPerBoxUsed = unit.piecesPerBox,
          boxesPerCartonUsed = unit.boxesPerCarton
        )
      }
    }
  }

  /**
   * Resolves Supplier Piece, Box, and Carton costs together using [resolveSupplierUnitCost].
   */
  fun resolveSupplierSchedule(
    product: Product,
    productUnit: ProductUnit,
    supplierMapping: ProductSupplier? = null
  ): ResolvedUnitSchedule {
    return ResolvedUnitSchedule(
      piece = resolveSupplierUnitCost(product, productUnit, supplierMapping, UnitType.PIECE),
      box = resolveSupplierUnitCost(product, productUnit, supplierMapping, UnitType.BOX),
      carton = resolveSupplierUnitCost(product, productUnit, supplierMapping, UnitType.CARTON)
    )
  }

  /**
   * Preserves a user-entered manual unit rate during unit/party changes when [hasManualOverride] is true.
   * Rejects negative rates.
   */
  fun resolveRatePreservingManualOverride(
    manualOverrideRatePaise: Long?,
    hasManualOverride: Boolean,
    autoResolvedRatePaise: Long
  ): ResolvedUnitRate? {
    require(autoResolvedRatePaise >= 0L) { "Auto-resolved rate cannot be negative: $autoResolvedRatePaise" }
    if (!hasManualOverride) return null
    val overrideRate = requireNotNull(manualOverrideRatePaise) {
      "Manual override flag is set but override rate is null."
    }
    require(overrideRate >= 0L) { "Manual override rate cannot be negative: $overrideRate" }
    return ResolvedUnitRate(
      ratePaise = overrideRate,
      unitType = UnitType.PIECE, // Caller retains its active unitType
      sourceKind = PricingSourceKind.MANUAL_OVERRIDE
    )
  }

  private fun safeMultiply(a: Long, b: Long, label: String): Long {
    return try {
      Math.multiplyExact(a, b)
    } catch (e: ArithmeticException) {
      throw IllegalArgumentException("$label overflowed 64-bit integer range ($a * $b).", e)
    }
  }
}
