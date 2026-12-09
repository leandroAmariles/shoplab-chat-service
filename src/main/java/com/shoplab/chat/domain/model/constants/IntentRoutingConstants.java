package com.shoplab.chat.domain.model.constants;

import java.util.List;
import java.util.Map;

/**
 * Bilingual (es/pt) lexicon terms and patterns for deterministic F3 intent classification (specs/LAB-36).
 */
public final class IntentRoutingConstants {

    public static final String RULE_BASED_CLASSIFIER_ID = "rule-based-v1";
    public static final String ML_SERVICE_CLASSIFIER_ID = "ml-service";
    public static final String LLM_CLASSIFIER_ID = "llm-v1";
    /** Confidence given to the intent a short follow-up inherits from the question before it (specs/LAB-36). */
    public static final double FOLLOW_UP_INHERITED_CONFIDENCE = 0.75;
    public static final String DISABLED_CLASSIFIER_ID = "disabled";
    public static final String UNKNOWN_CLASSIFIER_ID = "unknown";

    public static final List<String> COURTESY_PREFIXES = List.of(
            "hola", "buenos dias", "buenas tardes", "buenas noches", "buenas", "hey", "hello", "hi",
            "ola", "bom dia", "boa tarde", "boa noite", "gracias", "muchas gracias", "obrigado", "obrigada",
            "por favor", "disculpa", "perdona", "oye");

    public static final List<String> ORDER_STRONG_PHRASES = List.of(
            "mi pedido", "mis pedidos", "meu pedido", "meus pedidos", "numero de pedido", "numero do pedido",
            "rastrear", "rastreamento", "seguimiento", "codigo de rastreo", "codigo de seguimiento",
            "donde esta mi", "onde esta meu", "llego danado", "llego roto", "no llego", "nao chegou",
            "pedido atrasado", "entrega atrasada", "cancelar mi pedido", "cancelar pedido",
            "estado de mi pedido", "status do pedido", "paquete perdido", "envio retrasado");

    public static final List<String> POLICY_STRONG_PHRASES = List.of(
            "politica de", "politicas de", "plazo para devolver", "plazo de devolucion", "prazo de devolucao",
            "como devolver", "puedo devolver", "posso devolver", "devolver un producto", "devolver producto",
            "devolucion", "devoluciones", "devolucao", "reembolso", "reembolsos", "estorno",
            "garantia legal", "garantia extendida", "reclamar garantia", "garantia",
            "metodos de pago", "formas de pago", "pagar en cuotas", "cuotas", "parcelamento", "boleto",
            "vales", "vale compra", "privacidad", "datos personales", "privacidade", "cookies",
            "costos de envio", "costo de envio", "plazos de entrega", "prazo de entrega", "frete",
            "cambios y cancelaciones", "faq", "preguntas frecuentes");

    public static final List<String> PRODUCT_STRONG_PHRASES = List.of(
            "busco", "estoy buscando", "quiero comprar", "necesito comprar", "procuro", "quero comprar",
            "recomiendame", "tienen", "hay stock", "en stock", "disponible", "disponibles", "em estoque",
            "catalogo", "por menos de", "menos de", "hasta", "mas baratos", "mas baratas", "economico",
            "entre ", "zapatillas", "zapato", "zapatos", "tenis", "botas", "calzado", "calcados",
            "reloj", "relojes", "relogio", "relogios", "mochila", "mochilas", "maleta", "bolso",
            "mueble", "muebles", "silla", "mesa", "dormitorio", "decoracion", "cama",
            "perfume", "perfumes", "belleza", "bebe", "juguetes", "brinquedos",
            "herramientas", "jardin", "ferramentas", "electronica", "auriculares", "portatil",
            "camiseta", "ropa", "deporte", "deportivo", "esporte", "informatica", "telefono", "celular");

    /**
     * Phrases that ask whether the shop sells something or state a need to buy it, whatever the product is
     * (specs/LAB-145). They make a product question even when the product is not in the lexicon above.
     */
    public static final List<String> PRODUCT_SALES_PHRASES = List.of(
            "venden", "vende", "vendem", "vendes", "necesito un", "necesito una", "necesito unos", "necesito unas");

    public static final Map<String, List<String>> TOPIC_KEYWORDS = Map.of(
            "returns", List.of("devolver", "devolucion", "devoluciones", "devolucao", "reembolso",
                    "reembolsos", "estorno", "cambio", "cambios"),
            "warranty", List.of("garantia", "reclamar garantia", "defecto", "garantia extendida"),
            "payments", List.of("pago", "pagos", "pagar", "cuota", "cuotas", "parcela", "boleto",
                    "tarjeta", "vales", "vale", "pagamento"),
            "privacy", List.of("privacidad", "privacidade", "datos personales", "cookies", "derechos"),
            "shipping", List.of("envio", "envios", "entrega", "plazo de entrega", "costo de envio",
                    "seguimiento", "rastrear", "rastreamento", "frete", "transporte"));

    public static final Map<String, String> PRODUCT_CATEGORY_MAP = Map.ofEntries(
            Map.entry("zapatilla", "fashion_shoes"),
            Map.entry("zapatillas", "fashion_shoes"),
            Map.entry("zapato", "fashion_shoes"),
            Map.entry("zapatos", "fashion_shoes"),
            Map.entry("tenis", "fashion_shoes"),
            Map.entry("botas", "fashion_shoes"),
            Map.entry("calzado", "fashion_shoes"),
            Map.entry("calcados", "fashion_shoes"),
            Map.entry("reloj", "watches_gifts"),
            Map.entry("relojes", "watches_gifts"),
            Map.entry("relogio", "watches_gifts"),
            Map.entry("relogios", "watches_gifts"),
            Map.entry("mochila", "luggage_accessories"),
            Map.entry("mochilas", "luggage_accessories"),
            Map.entry("maleta", "luggage_accessories"),
            Map.entry("perfume", "perfumery"),
            Map.entry("perfumes", "perfumery"),
            Map.entry("bebe", "baby"),
            Map.entry("juguete", "toys"),
            Map.entry("juguetes", "toys"),
            Map.entry("brinquedo", "toys"),
            Map.entry("brinquedos", "toys"),
            Map.entry("mueble", "furniture_decor"),
            Map.entry("muebles", "furniture_decor"),
            Map.entry("herramienta", "garden_tools"),
            Map.entry("herramientas", "garden_tools"),
            Map.entry("jardin", "garden_tools"),
            Map.entry("ferramentas", "garden_tools"),
            Map.entry("electronica", "electronics"),
            Map.entry("auriculares", "audio"),
            Map.entry("informatica", "computers_accessories"),
            Map.entry("portatil", "computers_accessories"),
            Map.entry("deporte", "sports_leisure"),
            Map.entry("deportivo", "sports_leisure"),
            Map.entry("esporte", "sports_leisure"));

    public static final List<String> FOLLOW_UP_PREFIXES = List.of(
            "y ", "mas ", "pero ", "cuanto ", "cuales ", "en stock", "disponibles", "baratos", "baratas",
            "menos de", "e ", "mais ");

    private IntentRoutingConstants() {
    }
}
