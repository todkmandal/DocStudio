package com.docstudio.core.templates

/**
 * A passport / visa photo requirement for one country or territory. Sizes are
 * in millimetres. The catalog is intentionally data driven so the UI can offer
 * every country without a giant enum and can show an official-requirement
 * preview before printing.
 *
 * Photo rules change and consulates sometimes ask for stricter local rules,
 * so the UI always asks the operator to confirm on the official source.
 */
data class PassportStandard(
    val id: String,
    val countryCode: String,
    val countryName: String,
    val documentLabel: String = "Passport",
    val widthMm: Double,
    val heightMm: Double,
    val headMinMm: Double,
    val headMaxMm: Double,
    val headNote: String,
    val backgroundNote: String,
    val officialNote: String,
    val officialSourceName: String,
    val officialSourceUrl: String,
    val backgroundArgb: Int = 0xFFFFFFFF.toInt(),
) {
    val displayName: String
        get() = "$countryName $documentLabel (${formatSize(widthMm)} × ${formatSize(heightMm)} mm)"

    val shortName: String get() = countryName
    val widthInch: Double get() = widthMm / 25.4
    val heightInch: Double get() = heightMm / 25.4
    val aspectRatio: Float get() = (widthMm / heightMm).toFloat()
    val headMinFraction: Float get() = (headMinMm / heightMm).toFloat().coerceIn(0f, 1f)
    val headMaxFraction: Float get() = (headMaxMm / heightMm).toFloat().coerceIn(0f, 1f)

    /** Text suitable for the top hint line on a printed sheet. */
    val sheetHint: String get() = "$headNote · $backgroundNote · Print at 100%, cut on the frames"

    private fun formatSize(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString() else String.format(java.util.Locale.US, "%.1f", value)
}

private data class PhotoProfile(
    val id: String,
    val documentLabel: String,
    val widthMm: Double,
    val heightMm: Double,
    val headMinMm: Double,
    val headMaxMm: Double,
    val headNote: String,
    val backgroundNote: String,
    val officialNote: String,
    val officialSourceName: String,
    val officialSourceUrl: String,
    val backgroundArgb: Int = 0xFFFFFFFF.toInt(),
)

private object PassportProfiles {
    val ICAO = PhotoProfile(
        id = "icao",
        documentLabel = "Passport",
        widthMm = 35.0,
        heightMm = 45.0,
        headMinMm = 32.0,
        headMaxMm = 36.0,
        headNote = "Head 32–36 mm (chin to crown)",
        backgroundNote = "plain white or light background",
        officialNote = "ICAO Doc 9303 photo: 35 × 45 mm, head 32–36 mm from chin to crown, " +
            "full face looking straight at the camera, neutral expression, mouth closed, eyes open and visible, " +
            "no glasses or head covering (unless worn daily for religious or medical reasons), " +
            "plain light background, taken within the last 6 months.",
        officialSourceName = "ICAO Doc 9303 (Machine Readable Travel Documents)",
        officialSourceUrl = "https://www.icao.int/publications/pages/publication.aspx?docnum=9303",
    )

    val US = PhotoProfile(
        id = "us",
        documentLabel = "Passport",
        widthMm = 51.0,
        heightMm = 51.0,
        headMinMm = 25.0,
        headMaxMm = 35.0,
        headNote = "Head 25–35 mm (1–1⅜ in) from chin to top of head",
        backgroundNote = "plain white or off-white background",
        officialNote = "U.S. passport photo: 2 × 2 in (51 × 51 mm), head 1–1⅜ in (25–35 mm) from bottom of chin " +
            "to top of head, eye height 1⅛–1⅜ in from bottom, plain white/off-white background, " +
            "neutral expression, both eyes open, no glasses, taken within the last 6 months.",
        officialSourceName = "U.S. Department of State — Passport Photos",
        officialSourceUrl = "https://travel.state.gov/content/travel/en/passports/how-apply/photos.html",
    )

    val INDIA = PhotoProfile(
        id = "india",
        documentLabel = "Passport",
        widthMm = 51.0,
        heightMm = 51.0,
        headMinMm = 25.0,
        headMaxMm = 35.0,
        headNote = "Face 25–35 mm, centred on white background",
        backgroundNote = "plain white background, no shadows",
        officialNote = "Indian passport photo: 2 × 2 in (51 × 51 mm) with plain white background, " +
            "face centred and covering about 70–80% of the frame, no uniform/camouflage, " +
            "no spectacles, neutral expression, colour photo taken within the last 6 months. " +
            "Carry a 35 × 45 mm copy as some centres also request it.",
        officialSourceName = "Passport Seva (Ministry of External Affairs, India)",
        officialSourceUrl = "https://www.passportindia.gov.in/AppOnlineProject/welcomeLink",
    )

    val UK = PhotoProfile(
        id = "uk",
        documentLabel = "Passport",
        widthMm = 35.0,
        heightMm = 45.0,
        headMinMm = 29.0,
        headMaxMm = 34.0,
        headNote = "Head 29–34 mm (chin to crown)",
        backgroundNote = "plain light background (cream/light grey)",
        officialNote = "UK passport digital/printed photo: 35 × 45 mm, head 29–34 mm from chin to crown, " +
            "plain light background, face forward with neutral expression, mouth closed, eyes visible, " +
            "no glasses, no head covering except for religious/medical reasons, taken within the last month.",
        officialSourceName = "GOV.UK — Passport photo rules",
        officialSourceUrl = "https://www.gov.uk/photos-for-passports",
    )

    val SCHENGEN = PhotoProfile(
        id = "schengen",
        documentLabel = "Passport / Visa",
        widthMm = 35.0,
        heightMm = 45.0,
        headMinMm = 32.0,
        headMaxMm = 36.0,
        headNote = "Head 32–36 mm (chin to crown)",
        backgroundNote = "plain light-coloured background",
        officialNote = "Schengen / EU passport & visa photo: 35 × 45 mm, head 32–36 mm from chin to crown, " +
            "plain light background, face centred and straight to camera, neutral expression, mouth closed, " +
            "no glasses, taken within the last 6 months (max 9 months for some consulates).",
        officialSourceName = "European Commission / EU visa photo requirements",
        officialSourceUrl = "https://home-affairs.ec.europa.eu/policies/schengen-borders-and-visa/visa-policy_en",
    )

    val CANADA = PhotoProfile(
        id = "canada",
        documentLabel = "Passport",
        widthMm = 50.0,
        heightMm = 70.0,
        headMinMm = 31.0,
        headMaxMm = 36.0,
        headNote = "Face 31–36 mm (chin to crown)",
        backgroundNote = "plain white background",
        officialNote = "Canadian passport photo: 50 × 70 mm, face 31–36 mm from chin to crown, " +
            "white background, neutral expression, no glasses, taken within the last 6 months; " +
            "the back of the photo must be stamped/dated by the photographer.",
        officialSourceName = "Government of Canada — Passport photos",
        officialSourceUrl = "https://www.canada.ca/en/immigration-refugees-citizenship/services/canadian-passports/photos.html",
    )

    val AUSTRALIA = PhotoProfile(
        id = "australia",
        documentLabel = "Passport",
        widthMm = 35.0,
        heightMm = 45.0,
        headMinMm = 32.0,
        headMaxMm = 36.0,
        headNote = "Head 32–36 mm (chin to crown)",
        backgroundNote = "plain white or light grey background",
        officialNote = "Australian passport photo: 35 × 45 mm, head 32–36 mm from chin to crown, " +
            "plain white or light grey background, neutral expression, mouth closed, no glasses, " +
            "taken within the last 6 months.",
        officialSourceName = "Australian Passport Office — Photo guidelines",
        officialSourceUrl = "https://www.passports.gov.au/photos",
    )

    val CHINA = PhotoProfile(
        id = "china",
        documentLabel = "Passport",
        widthMm = 33.0,
        heightMm = 48.0,
        headMinMm = 28.0,
        headMaxMm = 33.0,
        headNote = "Head 28–33 mm (chin to crown)",
        backgroundNote = "plain white background",
        officialNote = "Chinese passport photo: 33 × 48 mm, head 28–33 mm from chin to crown, " +
            "white background, face centred, neutral expression, no glasses, no headwear, " +
            "colour photo taken within the last 6 months.",
        officialSourceName = "China National Immigration Administration",
        officialSourceUrl = "https://www.nia.gov.cn/",
    )

    val JAPAN = PhotoProfile(
        id = "japan",
        documentLabel = "Passport",
        widthMm = 35.0,
        heightMm = 45.0,
        headMinMm = 32.0,
        headMaxMm = 36.0,
        headNote = "Head about 34 mm (32–36 mm)",
        backgroundNote = "plain white background",
        officialNote = "Japanese passport photo: 35 × 45 mm, head about 34 mm from chin to crown, " +
            "plain white background, face centred, neutral expression, no glasses, no hat, " +
            "taken within the last 6 months.",
        officialSourceName = "Ministry of Foreign Affairs of Japan — Passport photos",
        officialSourceUrl = "https://www.mofa.go.jp/mofaj/toko/passport/",
    )

    val UAE = PhotoProfile(
        id = "uae",
        documentLabel = "Passport / Visa",
        widthMm = 43.0,
        heightMm = 55.0,
        headMinMm = 38.0,
        headMaxMm = 44.0,
        headNote = "Face centred, about 70–80% of the photo height",
        backgroundNote = "plain white background",
        officialNote = "UAE passport / visa photo: 43 × 55 mm, white background, face centred and occupying " +
            "about 70–80% of the frame, neutral expression, no glasses, colour photo taken recently.",
        officialSourceName = "UAE ICP / Ministry of Foreign Affairs",
        officialSourceUrl = "https://icp.gov.ae/",
    )

    val MALAYSIA = PhotoProfile(
        id = "malaysia",
        documentLabel = "Passport",
        widthMm = 50.0,
        heightMm = 70.0,
        headMinMm = 25.0,
        headMaxMm = 35.0,
        headNote = "Face 25–35 mm, centred on white background",
        backgroundNote = "plain white background",
        officialNote = "Malaysian passport photo: 50 × 70 mm, white background, face centred, " +
            "neutral expression, no glasses, no head covering (except religious), taken recently.",
        officialSourceName = "Immigration Department of Malaysia",
        officialSourceUrl = "https://www.imi.gov.my/",
    )

    val INDONESIA = PhotoProfile(
        id = "indonesia",
        documentLabel = "Passport",
        widthMm = 40.0,
        heightMm = 60.0,
        headMinMm = 30.0,
        headMaxMm = 36.0,
        headNote = "Head 30–36 mm (about 50–70% of height)",
        backgroundNote = "plain background (white for e-passport; confirm with Imigrasi)",
        officialNote = "Indonesian passport photo: 40 × 60 mm (4 × 6 cm), face centred, neutral expression, " +
            "no glasses, recent colour photo. Background colour (white/red) depends on passport type — " +
            "confirm with the immigration office before printing.",
        officialSourceName = "Directorate General of Immigration (Imigrasi), Indonesia",
        officialSourceUrl = "https://www.imigrasi.go.id/",
    )

    val THAILAND = PhotoProfile(
        id = "thailand",
        documentLabel = "Passport",
        widthMm = 40.0,
        heightMm = 60.0,
        headMinMm = 32.0,
        headMaxMm = 36.0,
        headNote = "Head 32–36 mm (chin to crown)",
        backgroundNote = "plain white background",
        officialNote = "Thai passport photo: 40 × 60 mm (4 × 6 cm), face centred, neutral expression, " +
            "no glasses, white background, taken within the last 6 months.",
        officialSourceName = "Department of Consular Affairs, Thailand",
        officialSourceUrl = "https://www.consular.go.th/",
    )

    val VIETNAM = PhotoProfile(
        id = "vietnam",
        documentLabel = "Passport",
        widthMm = 40.0,
        heightMm = 60.0,
        headMinMm = 32.0,
        headMaxMm = 36.0,
        headNote = "Head 32–36 mm (chin to crown)",
        backgroundNote = "plain white background",
        officialNote = "Vietnamese passport photo: 40 × 60 mm (4 × 6 cm), white background, face centred, " +
            "neutral expression, no glasses, no headwear, taken recently.",
        officialSourceName = "Vietnam Immigration Department",
        officialSourceUrl = "https://xuatnhapcanh.gov.vn/",
    )

    val BRAZIL = PhotoProfile(
        id = "brazil",
        documentLabel = "Passport",
        widthMm = 50.0,
        heightMm = 70.0,
        headMinMm = 30.0,
        headMaxMm = 35.0,
        headNote = "Head 30–35 mm (chin to crown)",
        backgroundNote = "plain white background",
        officialNote = "Brazilian passport photo: 50 × 70 mm (5 × 7 cm), white background, face centred, " +
            "neutral expression, no glasses, no headwear, recent photo.",
        officialSourceName = "Polícia Federal — Passaporte Brasileiro",
        officialSourceUrl = "https://www.gov.br/pf/pt-br/assuntos/passaporte",
    )

    val HONG_KONG = PhotoProfile(
        id = "hong_kong",
        documentLabel = "Passport",
        widthMm = 40.0,
        heightMm = 50.0,
        headMinMm = 32.0,
        headMaxMm = 36.0,
        headNote = "Head 32–36 mm (chin to crown)",
        backgroundNote = "plain white background",
        officialNote = "HKSAR passport photo: 40 × 50 mm, head 32–36 mm from chin to crown, " +
            "plain white background, face centred, neutral expression, no glasses, taken within the last 6 months.",
        officialSourceName = "Hong Kong Immigration Department",
        officialSourceUrl = "https://www.immd.gov.hk/",
    )

    val profiles: Map<String, PhotoProfile> = listOf(
        ICAO, US, INDIA, UK, SCHENGEN, CANADA, AUSTRALIA, CHINA, JAPAN, UAE,
        MALAYSIA, INDONESIA, THAILAND, VIETNAM, BRAZIL, HONG_KONG,
    ).associateBy { it.id }
}

/**
 * Every country and territory in ISO 3166-1, each mapped to a real photo
 * profile. About 200 entries follow ICAO Doc 9303 (35 × 45 mm); countries with
 * a widely different official size get their own profile.
 */
object PassportStandardCatalog {

    private val profileAssignments: Map<String, String> = mapOf(
        "US" to "us", "PR" to "us", "GU" to "us", "VI" to "us", "AS" to "us", "MP" to "us", "UM" to "us",
        "IN" to "india",
        "GB" to "uk", "GG" to "uk", "JE" to "uk", "IM" to "uk", "GI" to "uk", "IO" to "uk",
        "CA" to "canada", "BM" to "canada",
        "AU" to "australia", "CX" to "australia", "CC" to "australia", "NF" to "australia", "HM" to "australia",
        "CN" to "china",
        "JP" to "japan",
        "AE" to "uae",
        "MY" to "malaysia",
        "ID" to "indonesia",
        "TH" to "thailand",
        "VN" to "vietnam",
        "BR" to "brazil",
        "HK" to "hong_kong",
        // EU / EEA / Schengen and closely associated countries.
        "AT" to "schengen", "BE" to "schengen", "BG" to "schengen", "HR" to "schengen",
        "CY" to "schengen", "CZ" to "schengen", "DK" to "schengen", "EE" to "schengen",
        "FI" to "schengen", "FR" to "schengen", "DE" to "schengen", "GR" to "schengen",
        "HU" to "schengen", "IS" to "schengen", "IT" to "schengen", "LV" to "schengen",
        "LI" to "schengen", "LT" to "schengen", "LU" to "schengen", "MT" to "schengen",
        "NL" to "schengen", "NO" to "schengen", "PL" to "schengen", "PT" to "schengen",
        "RO" to "schengen", "SK" to "schengen", "SI" to "schengen", "ES" to "schengen",
        "SE" to "schengen", "CH" to "schengen", "FO" to "schengen", "GL" to "schengen",
        "AX" to "schengen", "MC" to "schengen", "SM" to "schengen", "AD" to "schengen",
        "VA" to "schengen",
    )

    private val countryTable: String = """
        AF|Afghanistan
        AX|Åland Islands
        AL|Albania
        DZ|Algeria
        AS|American Samoa
        AD|Andorra
        AO|Angola
        AI|Anguilla
        AQ|Antarctica
        AG|Antigua and Barbuda
        AR|Argentina
        AM|Armenia
        AW|Aruba
        AU|Australia
        AT|Austria
        AZ|Azerbaijan
        BS|Bahamas
        BH|Bahrain
        BD|Bangladesh
        BB|Barbados
        BY|Belarus
        BE|Belgium
        BZ|Belize
        BJ|Benin
        BM|Bermuda
        BT|Bhutan
        BO|Bolivia
        BQ|Caribbean Netherlands
        BA|Bosnia and Herzegovina
        BW|Botswana
        BV|Bouvet Island
        BR|Brazil
        IO|British Indian Ocean Territory
        BN|Brunei
        BG|Bulgaria
        BF|Burkina Faso
        BI|Burundi
        CV|Cabo Verde
        KH|Cambodia
        CM|Cameroon
        CA|Canada
        KY|Cayman Islands
        CF|Central African Republic
        TD|Chad
        CL|Chile
        CN|China
        CX|Christmas Island
        CC|Cocos (Keeling) Islands
        CO|Colombia
        KM|Comoros
        CG|Congo
        CD|DR Congo
        CK|Cook Islands
        CR|Costa Rica
        CI|Côte d'Ivoire
        HR|Croatia
        CU|Cuba
        CW|Curaçao
        CY|Cyprus
        CZ|Czechia
        DK|Denmark
        DJ|Djibouti
        DM|Dominica
        DO|Dominican Republic
        EC|Ecuador
        EG|Egypt
        SV|El Salvador
        GQ|Equatorial Guinea
        ER|Eritrea
        EE|Estonia
        SZ|Eswatini
        ET|Ethiopia
        FK|Falkland Islands
        FO|Faroe Islands
        FJ|Fiji
        FI|Finland
        FR|France
        GF|French Guiana
        PF|French Polynesia
        TF|French Southern Territories
        GA|Gabon
        GM|Gambia
        GE|Georgia
        DE|Germany
        GH|Ghana
        GI|Gibraltar
        GR|Greece
        GL|Greenland
        GD|Grenada
        GP|Guadeloupe
        GU|Guam
        GT|Guatemala
        GG|Guernsey
        GN|Guinea
        GW|Guinea-Bissau
        GY|Guyana
        HT|Haiti
        HM|Heard Island and McDonald Islands
        VA|Holy See
        HN|Honduras
        HK|Hong Kong
        HU|Hungary
        IS|Iceland
        IN|India
        ID|Indonesia
        IR|Iran
        IQ|Iraq
        IE|Ireland
        IM|Isle of Man
        IL|Israel
        IT|Italy
        JM|Jamaica
        JP|Japan
        JE|Jersey
        JO|Jordan
        KZ|Kazakhstan
        KE|Kenya
        KI|Kiribati
        KP|North Korea
        KR|South Korea
        KW|Kuwait
        KG|Kyrgyzstan
        LA|Laos
        LV|Latvia
        LB|Lebanon
        LS|Lesotho
        LR|Liberia
        LY|Libya
        LI|Liechtenstein
        LT|Lithuania
        LU|Luxembourg
        MO|Macao
        MG|Madagascar
        MW|Malawi
        MY|Malaysia
        MV|Maldives
        ML|Mali
        MT|Malta
        MH|Marshall Islands
        MQ|Martinique
        MR|Mauritania
        MU|Mauritius
        YT|Mayotte
        MX|Mexico
        FM|Micronesia
        MD|Moldova
        MC|Monaco
        MN|Mongolia
        ME|Montenegro
        MS|Montserrat
        MA|Morocco
        MZ|Mozambique
        MM|Myanmar
        NA|Namibia
        NR|Nauru
        NP|Nepal
        NL|Netherlands
        NC|New Caledonia
        NZ|New Zealand
        NI|Nicaragua
        NE|Niger
        NG|Nigeria
        NU|Niue
        NF|Norfolk Island
        MK|North Macedonia
        MP|Northern Mariana Islands
        NO|Norway
        OM|Oman
        PK|Pakistan
        PW|Palau
        PS|Palestine
        PA|Panama
        PG|Papua New Guinea
        PY|Paraguay
        PE|Peru
        PH|Philippines
        PN|Pitcairn Islands
        PL|Poland
        PT|Portugal
        PR|Puerto Rico
        QA|Qatar
        RE|Réunion
        RO|Romania
        RU|Russia
        RW|Rwanda
        BL|Saint Barthélemy
        SH|Saint Helena, Ascension and Tristan da Cunha
        KN|Saint Kitts and Nevis
        LC|Saint Lucia
        MF|Saint Martin
        PM|Saint Pierre and Miquelon
        VC|Saint Vincent and the Grenadines
        WS|Samoa
        SM|San Marino
        ST|Sao Tome and Principe
        SA|Saudi Arabia
        SN|Senegal
        RS|Serbia
        SC|Seychelles
        SL|Sierra Leone
        SG|Singapore
        SX|Sint Maarten
        SK|Slovakia
        SI|Slovenia
        SB|Solomon Islands
        SO|Somalia
        ZA|South Africa
        GS|South Georgia and the South Sandwich Islands
        SS|South Sudan
        ES|Spain
        LK|Sri Lanka
        SD|Sudan
        SR|Suriname
        SJ|Svalbard and Jan Mayen
        SE|Sweden
        CH|Switzerland
        SY|Syria
        TW|Taiwan
        TJ|Tajikistan
        TZ|Tanzania
        TH|Thailand
        TL|Timor-Leste
        TG|Togo
        TK|Tokelau
        TO|Tonga
        TT|Trinidad and Tobago
        TN|Tunisia
        TR|Türkiye
        TM|Turkmenistan
        TC|Turks and Caicos Islands
        TV|Tuvalu
        UG|Uganda
        UA|Ukraine
        AE|United Arab Emirates
        GB|United Kingdom
        US|United States
        UM|U.S. Minor Outlying Islands
        UY|Uruguay
        UZ|Uzbekistan
        VU|Vanuatu
        VE|Venezuela
        VN|Vietnam
        VG|British Virgin Islands
        VI|U.S. Virgin Islands
        WF|Wallis and Futuna
        EH|Western Sahara
        YE|Yemen
        ZM|Zambia
        ZW|Zimbabwe
    """.trimIndent()

    /** All countries and territories, sorted by country name. */
    val all: List<PassportStandard> = countryTable.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size < 2) return@mapNotNull null
            val code = parts[0].trim().uppercase()
            val name = parts[1].trim()
            val profile = PassportProfiles.profiles[profileAssignments[code]] ?: PassportProfiles.ICAO
            val isIcao = profile.id == "icao"
            PassportStandard(
                id = "$code-${profile.id}",
                countryCode = code,
                countryName = name,
                documentLabel = profile.documentLabel,
                widthMm = profile.widthMm,
                heightMm = profile.heightMm,
                headMinMm = profile.headMinMm,
                headMaxMm = profile.headMaxMm,
                headNote = profile.headNote,
                backgroundNote = profile.backgroundNote,
                officialNote = if (isIcao) {
                    "${profile.officialNote.replace("ICAO Doc 9303 photo:", "Standard passport photo for $name (ICAO Doc 9303):")} " +
                        "Confirm any country-specific addendum with the embassy or passport office of $name."
                } else {
                    profile.officialNote
                },
                officialSourceName = profile.officialSourceName,
                officialSourceUrl = profile.officialSourceUrl,
                backgroundArgb = profile.backgroundArgb,
            )
        }
        .sortedBy { it.countryName.lowercase() }
        .toList()

    val default: PassportStandard
        get() = byCountryCode("IN") ?: all.first()

    fun byCountryCode(code: String): PassportStandard? =
        all.firstOrNull { it.countryCode.equals(code.trim(), ignoreCase = true) }

    fun byId(id: String): PassportStandard? =
        all.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    /** Case-insensitive search across country name, ISO code and size text. */
    fun search(query: String): List<PassportStandard> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return all
        return all.filter { standard ->
            standard.countryName.lowercase().contains(q) ||
                standard.countryCode.lowercase().contains(q) ||
                standard.id.lowercase().contains(q) ||
                standard.documentLabel.lowercase().contains(q)
        }
    }

    val profiles: List<Pair<String, List<PassportStandard>>> get() = listOf(
        "35 × 45 mm (ICAO / most countries)" to all.filter {
            it.widthMm == 35.0 && it.heightMm == 45.0 && it.id != "GB-uk" && !it.id.contains("schengen")
        },
        "Other official sizes" to all.filter {
            !(it.widthMm == 35.0 && it.heightMm == 45.0)
        },
    )
}
