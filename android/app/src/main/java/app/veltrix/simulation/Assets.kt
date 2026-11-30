package app.veltrix.simulation

data class Asset(val id: String, val ticker: String, val name: String, val tokenized: Boolean)

val assets = listOf(
    Asset("bitcoin", "BTC", "Bitcoin", false),
    Asset("ethereum", "ETH", "Ethereum", false),
    Asset("solana", "SOL", "Solana", false),
    Asset("the-open-network", "TON", "Toncoin", false),
    Asset("tether", "USDT", "Tether", false),
    Asset("usd-coin", "USDC", "USDC", false),
    Asset("binancecoin", "BNB", "BNB", false),
    Asset("ripple", "XRP", "XRP", false),
    Asset("dogecoin", "DOGE", "Dogecoin", false),
    Asset("cardano", "ADA", "Cardano", false),
    Asset("tron", "TRX", "TRON", false),
    Asset("avalanche-2", "AVAX", "Avalanche", false),
    Asset("chainlink", "LINK", "Chainlink", false),
    Asset("polkadot", "DOT", "Polkadot", false),
    Asset("litecoin", "LTC", "Litecoin", false),
    Asset("bitcoin-cash", "BCH", "Bitcoin Cash", false),
    Asset("shiba-inu", "SHIB", "Shiba Inu", false),
    Asset("pepe", "PEPE", "Pepe", false),
    Asset("sui", "SUI", "Sui", false),
    Asset("stellar", "XLM", "Stellar", false),
    Asset("monero", "XMR", "Monero", false),
    Asset("near", "NEAR", "NEAR Protocol", false),
    Asset("cosmos", "ATOM", "Cosmos", false),
    Asset("aptos", "APT", "Aptos", false),
    Asset("arbitrum", "ARB", "Arbitrum", false),
    Asset("optimism", "OP", "Optimism", false),
    Asset("uniswap", "UNI", "Uniswap", false),
    Asset("hedera-hashgraph", "HBAR", "Hedera", false),
    Asset("ethereum-classic", "ETC", "Ethereum Classic", false),
    Asset("polygon-ecosystem-token", "POL", "Polygon", false),
    Asset("apple-xstock", "AAPLx", "Apple xStock", true),
    Asset("nvidia-xstock", "NVDAx", "NVIDIA xStock", true),
    Asset("microsoft-xstock", "MSFTx", "Microsoft xStock", true),
    Asset("tesla-xstock", "TSLAx", "Tesla xStock", true),
    Asset("amazon-xstock", "AMZNx", "Amazon xStock", true),
    Asset("alphabet-xstock", "GOOGLx", "Alphabet xStock", true),
    Asset("meta-xstock", "METAx", "Meta xStock", true)
)
val assetById = assets.associateBy(Asset::id)
fun ticker(id: String): String = assetById[id]?.ticker ?: id
