package com.metrokeyboard.engine.tinyfix.rules

import com.metrokeyboard.engine.tinyfix.Js
import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import com.metrokeyboard.engine.tinyfix.Turkish.upperTr
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.followsHarmony
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.isVoicelessFinal
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.lastVowel

/** A canonical multi-word phrase: display form, whether suffixes take an apostrophe, optional context gate ("era", "day", "work"). */
class CanonicalPhrase(val display: String, val apos: Boolean, val context: String?)

/** A head word split off a word: "beyde" -> head "bey", suffix "de". */
class HeadSplit(val head: String, val displayHead: String, val suffix: String, val hadApostrophe: Boolean)

/** A calendar word split off a word: "aralıka" -> stem "aralık", suffix "a". */
class StemSplit(val stem: String, val suffix: String, val hadApostrophe: Boolean)

/** Port of tinyfix-tr src/rules/proper-names.ts (TDK proper-name tables and suffix checks). Sets keep TS order. */
object ProperNames {
    /** Months and weekdays: capitalized per TDK ONLY when tied to a specific calendar date ("17 Aralık'a", "12 Haziran 2027 Cumartesi"). */
    val MONTHS: Set<String> = linkedSetOf(
      "ocak", "şubat", "mart", "nisan", "mayıs", "haziran",
      "temmuz", "ağustos", "eylül", "ekim", "kasım", "aralık",
    )

    val WEEKDAYS: Set<String> = linkedSetOf(
      "pazartesi", "salı", "çarşamba", "perşembe", "cuma", "cumartesi", "pazar",
    )

    /**
     * TDK institution, organization, board, assembly, and workplace head words (singular/P3sg).
     * Suffixes attached to these take NO apostrophe per TDK ("Türk Dil Kurumundan", "Ankara Üniversitesine",
     * "Bakanlar Kurulunun", "Mavi Köşe Bakkaliyesinden").
     * Exceptions: "Avrupa Birliği'ne" (TDK explicit exception) and "Rusya Federasyonu'na" (state name).
     */
    val INSTITUTION_HEADS: Set<String> = linkedSetOf(
      "kurumu", "kuruluşu", "kurulu", "bakanlığı", "müdürlüğü", "başkanlığı",
      "üniversitesi", "fakültesi", "enstitüsü", "yüksekokulu", "okulu", "ilkokulu",
      "ortaokulu", "lisesi", "koleji", "akademisi", "bölümü", "rektörlüğü", "dekanlığı",
      "meclisi", "belediyesi", "valiliği", "kaymakamlığı", "muhtarlığı", "mahkemesi",
      "savcılığı", "başsavcılığı", "barosu", "komisyonu", "komitesi", "heyeti", "konseyi", "senatosu",
      "oturumu", "birleşimi", "hastanesi", "polikliniği", "kliniği", "eczanesi",
      "kütüphanesi", "tiyatrosu", "tiyatroları", "operası", "balesi", "konservatuvarı", "müzesi",
      "bankası", "borsası", "ajansı", "vakfı", "derneği", "odası", "sendikası",
      "federasyonu", "konfederasyonu", "birliği", "partisi", "teşkilatı", "örgütü",
      "idaresi", "müsteşarlığı", "koordinatörlüğü", "temsilciliği", "konsolosluğu",
      "büyükelçiliği", "elçiliği", "komutanlığı", "emniyeti",
      "şirketi", "holdingi", "ortaklığı", "kooperatifi", "işletmesi", "fabrikası", "atölyesi", "matbaası",
      "yayınevi", "kitabevi", "basımevi", "öğretmenevi", "polisevi", "orduevi",
      "mağazası", "marketi", "bakkaliyesi", "pastanesi", "fırını", "lokantası",
      "restoranı", "kafesi", "oteli", "kulübü", "yolları", "havayolları", "demiryolları",
      "karayolları", "petrolleri", "enerjisi", "telekomu", "cemiyeti", "çiftliği",
    )

    /** Officer/leader title heads immediately following a proper institution ("Türk Dil Kurumu Başkanı'na", "Ankara Üniversitesi Rektörü'ne"). */
    val OFFICER_TITLE_HEADS: Set<String> = linkedSetOf(
      "başkanı", "müdürü", "rektörü", "dekanı", "bakanı", "komutanı", "başsavcısı",
      "savcısı", "sekreteri", "sözcüsü", "temsilcisi", "müsteşarı", "valisi", "kaymakamı", "yardımcısı",
    )

    /** Optional preceding modifiers for a 2-word officer title after an institution ("Genel Müdürü", "Genel Başkanı", "Genel Sekreteri", "Başkan Yardımcısı"). */
    val OFFICER_TITLE_MODS: Set<String> = linkedSetOf(
      "genel", "başkan", "belediye", "okul", "bölüm", "cumhuriyet", "meclis", "yüksek",
    )

    /** Institution heads that need an explicit proper-name anchor before them to be capitalized (generic alone: "tıp fakültesi"). */
    val GENERIC_ALONE_INST_HEADS: Set<String> = linkedSetOf(
      "fakültesi", "bölümü", "okulu", "ilkokulu", "ortaokulu", "lisesi", "enstitüsü",
      "yüksekokulu", "hastanesi", "kliniği", "polikliniği", "eczanesi", "kütüphanesi",
      "müdürlüğü", "başkanlığı", "komisyonu", "komitesi", "mahkemesi", "odası",
      "derneği", "vakfı", "sendikası", "şirketi", "kooperatifi", "işletmesi",
      "fabrikası", "atölyesi", "mağazası", "marketi", "fırını", "lokantası",
      "restoranı", "kafesi", "oteli", "kulübü", "partisi", "birliği", "meclisi",
      "kurulu", "kurumu", "bankası", "ajansı", "belediyesi", "valiliği", "kaymakamlığı",
      "tiyatrosu", "operası", "müzesi", "merkezi", "ortaklığı", "pastanesi", "bakkaliyesi",
      "yolları", "petrolleri", "üniversitesi", "bakanlığı", "koleji", "akademisi",
    )

    /** Generic modifier words that alone (without a proper-name anchor) form lowercase generic phrases like "tıp fakültesi", "devlet hastanesi", "ilçe belediyesi". */
    val GENERIC_INST_MODIFIERS: Set<String> = linkedSetOf(
      "tıp", "hukuk", "mühendislik", "fen", "edebiyat", "iktisat", "işletme", "eğitim",
      "mimarlık", "eczacılık", "ilahiyat", "iletişim", "ziraat", "veteriner", "turizm",
      "devlet", "özel", "şehir", "ilçe", "il", "bölge", "araştırma", "eğitim", "semt",
      "mahalle", "köy", "merkez", "genel", "yeni", "eski", "büyük", "küçük", "ilk", "son",
      "sağlık", "kültür", "spor", "sanat", "bilim", "çocuk", "kadın", "erkek", "kız",
      "askeri", "askerî", "belediye", "halk", "kamu", "anonim", "limited", "ticaret",
      "siyasal", "bilgiler", "idari", "iktisadi", "bilimler", "dil", "dili", "edebiyatı",
      "tarih", "matematik", "fizik", "kimya", "biyoloji", "psikoloji", "sosyoloji",
      "felsefe", "coğrafya", "bilgisayar", "elektrik", "elektronik", "makine", "inşaat",
      "endüstri", "gıda", "çevre", "orman", "maden", "jeoloji", "harita", "tekstil",
      "diş", "hekimliği", "hemşirelik", "güzel", "sanatlar", "sahne", "müzik",
      "ticari", "meslek", "teknik", "anadolu", "fen", "imam", "hatip", "sosyal",
      "güvenlik", "üst", "düzenleme", "denetleme", "bankacılık", "radyo", "televizyon",
      "hava", "demir", "kara", "su", "işleri", "petrolleri", "cumhuriyet", "millet",
      "bakanlar", "yüksek", "öğretim", "yükseköğretim", "millî", "milli", "içişleri",
      "dışişleri", "adalet", "maliye", "hazine", "sanayi", "teknoloji", "tarım",
      "şehircilik", "ulaştırma", "altyapı", "çalışma", "gençlik", "aile", "savunma",
      "enerji", "tabii", "kaynaklar", "meteoroloji", "emniyet", "diyanet", "büyükşehir",
      "köşe", "mavi", "çam", "sakura", "dokuz", "eylül", "on", "sekiz", "mart",
      "ondokuz", "mayıs", "yirmi", "sütçü", "namık", "orta", "doğu", "batı", "kuzey",
      "güney", "ziraat", "vakıf", "iş", "garanti", "yapı", "kredi",
    )

    /** Words that CANNOT serve as an unanchored first word of a compositional institution name (prepositions, verbs, determiners, adjectives). */
    val NON_INST_PREFIX: Set<String> = linkedSetOf(
      "bir", "bu", "şu", "o", "her", "hiç", "bazı", "tüm", "bütün", "diğer", "başka",
      "aynı", "yeni", "eski", "iyi", "kötü", "güzel", "büyük", "küçük", "uzun", "kısa",
      "ilk", "son", "ikinci", "üçüncü", "geçen", "gelecek", "yarın", "bugün", "dün",
      "sabah", "akşam", "gece", "hafta", "ay", "yıl", "için", "göre", "kadar", "sonra",
      "önce", "karşı", "doğru", "boyunca", "hakkında", "üzerine", "ile", "ve", "veya",
      "ama", "fakat", "ancak", "çünkü", "de", "da", "ki", "mi", "mı", "mu", "mü",
      "çok", "az", "daha", "en", "pek", "hem", "ne", "ya", "ben", "sen", "biz", "siz",
      "onlar", "benim", "senin", "onun", "bizim", "sizin", "onların", "kendi",
      "köşedeki", "mahalledeki", "yakındaki", "karşıdaki", "yanındaki", "buradaki",
      "oradaki", "şuradaki", "bizimki", "yıllık", "devlet", "özel", "tıp", "hukuk",
      "mühendislik", "eğitim", "sağlık", "spor", "kültür", "semt", "il", "ilçe",
      "köy", "mahalle", "şehir", "bölge", "merkez", "genel",
    )

    /** TDK geographic, urban, and landmark head words that take capitalization AND apostrophe after a proper name. */
    val GEO_HEADS: Set<String> = linkedSetOf(
      "dağı", "dağları", "sıradağları", "gölü", "gölleri", "denizi", "okyanusu", "okyanus",
      "nehri", "ırmağı", "deresi", "boğazı", "körfezi", "kanalı", "şelalesi",
      "yarımadası", "takımadası", "burnu",
      "ovası", "yaylası", "platosu", "kanyonu", "çölü", "ormanı", "mağarası",
      "havzası",
      "mahallesi", "caddesi", "sokağı", "bulvarı", "meydanı", "parkı", "şehitliği",
      "sarayı", "köşkü", "hisarı", "köprüsü", "kulesi", "camisi", "camii", "türbesi", "anıtı",
      "katedrali", "manastırı", "tapınağı", "külliyesi", "kervansarayı",
      "havalimanı", "garı", "stadyumu",
    )

    /** State/polity head words (capitalize + apostrophe after a proper name). */
    val STATE_HEADS: Set<String> = linkedSetOf(
      "cumhuriyeti", "devleti", "imparatorluğu", "krallığı", "prensliği",
      "beyliği", "hanlığı", "sultanlığı", "kağanlığı",
    )

    /** Historical event/war/treaty/era head words (capitalize + apostrophe after a proper place/nationality). */
    val EVENT_HEADS: Set<String> = linkedSetOf(
      "savaşı", "muharebesi", "antlaşması", "anlaşması",
      "ihtilali", "devrimi", "fermanı", "göçü", "devri",
    )

    /** Direction modifiers capitalized BEFORE a proper place ("Batı Anadolu", "Doğu Karadeniz"), never after ("Anadolu'nun batısı"). */
    val DIRECTIONS: Set<String> = linkedSetOf(
      "doğu", "batı", "kuzey", "güney", "orta", "iç",
      "kuzeydoğu", "kuzeybatı", "güneydoğu", "güneybatı",
    )

    /** Abbreviated titles placed before a person name ("Prof. Dr. Halil İnalcık", "Av. Melike Sönmez", "Op. Dr. Sinan Güler"). */
    val PRE_TITLES_ABBR: Set<String> = linkedSetOf(
      "prof", "doç", "doc", "yrd", "op", "uzm", "dr", "av",
      "öğr", "ogr", "gör", "gor", "müh", "muh", "mim", "ecz", "dt", "vet", "arb", "sn", "hz",
      "mr", "mrs", "ms",
    )

    /** Unabbreviated titles & ranks capitalized before a person name ("Cumhurbaşkanı İsmet İnönü", "Albay Nurettin Şahin", "Bayan Elif Tan"). */
    val PRE_TITLES_FULL: Set<String> = linkedSetOf(
      "bay", "bayan", "cumhurbaşkanı", "başbakan", "bakan", "vali", "kaymakam",
      "başkan", "müdür", "dekan", "rektör", "profesör", "doçent", "doktor", "avukat",
      "hâkim", "hakim", "savcı", "başsavcı", "komiser", "başkomiser", "müfettiş", "kaptan",
      "albay", "yarbay", "binbaşı", "yüzbaşı", "üsteğmen", "teğmen", "asteğmen",
      "astsubay", "başçavuş", "çavuş", "general", "orgeneral", "korgeneral", "tümgeneral",
      "tuğgeneral", "mareşal", "amiral", "oramiral", "koramiral", "tümamiral", "tuğamiral",
      "komutan", "büyükelçi", "başkonsolos", "konsolos", "başhekim", "başöğretmen",
      "sultan", "padişah", "şehzade", "kral", "kraliçe", "prens", "prenses",
      "imparator", "çar", "mimar", "gazi", "hazreti", "şeyh", "imam", "hacı",
    )

    /** Official titles capitalized directly after "Sayın" ("Sayın Başkan", "Sayın Müdür", "Sayın Büyükelçi"; NOT "Sayın hocam"). */
    val SAYIN_TITLES: Set<String> = linkedSetOf(
      "başkan", "başkanım", "müdür", "müdürüm", "dekan", "dekanım", "rektör", "rektörüm",
      "vali", "valim", "kaymakam", "bakan", "bakanım", "büyükelçi", "komutan", "komutanım",
      "cumhurbaşkanı", "başbakan", "milletvekili", "savcı", "başsavcı", "hâkim", "hakim",
      "avukat", "profesör", "doçent", "doktor", "yargıç", "elçi", "konsolos", "başkonsolos",
      "general", "amiral", "albay", "müsteşar", "başhekim",
      "üyeler", "konuklar", "misafirler", "veliler", "öğrenciler", "katılımcılar",
      "dinleyiciler", "izleyiciler", "seyirciler", "milletvekilleri", "öğretmenler",
      "meslektaşlar", "meslektaşlarım", "hanımlar", "beyler",
    )

    /** First word of a 2-word official title after "Sayın" ("Sayın Genel Müdür", "Sayın Belediye Başkanı", "Sayın Cumhuriyet Başsavcısı"). */
    val SAYIN_COMPOUND_FIRST: Set<String> = linkedSetOf(
      "genel", "belediye", "okul", "bölüm", "cumhuriyet", "meclis", "kurul", "devlet", "millî", "milli",
    )

    /** Second/third word continuing an official title after "Sayın" ("Müdür Yardımcısı", "Genel Sekreter", "Belediye Başkanı"). */
    val SAYIN_COMPOUND_TAIL: Set<String> = linkedSetOf(
      "başkanı", "müdürü", "savcısı", "başsavcısı", "sekreteri", "sekreter", "yardımcısı",
      "kurulu", "üyesi", "müdür", "başkan", "bakanı", "komutanı", "vekil", "vekili",
    )

    /** Post-nominal honorific titles (capitalized AND take apostrophe after a person name: "Ayşe Hanım'a", "Orhan Bey'de"). */
    val POST_HONORIFICS: Set<String> = linkedSetOf("bey", "hanım", "efendi", "paşa", "ağa", "beyefendi", "hanımefendi")

    /** Post-nominal occupational/historical titles capitalized + apostrophe after a person name ("Ahmet Hoca'ya", "Mehmet Usta'nın", "Ali Çavuş'un", "Seyit Onbaşı'yı", "Temel Kaptan'a"). */
    val POST_TITLES_WITH_APOS: Set<String> = linkedSetOf(
      "hoca", "usta", "öğretmen", "çavuş", "onbaşı", "reis", "çelebi", "hatun", "kaptan",
    )

    /** Kinship words after a person name: stay LOWERCASE per TDK ("Tülay ablama", "Zehra halamın"), while proving the previous word is a person name. */
    val KINSHIP_STEMS: Set<String> = linkedSetOf(
      "abla", "abi", "ağabey", "hala", "teyze", "amca", "dayı", "enişte", "yenge",
      "dede", "nine", "babaanne", "anneanne",
    )

    /** Nominative person-relationship/occupation descriptors right before a person name ("arkadaşım Melek", "kardeşim Ateş", "komşumuz Bahar'ın", "yazar Defne Arslan"). */
    val PERSON_REL_BEFORE: Set<String> = linkedSetOf(
      "arkadaşım", "arkadaşımız", "komşum", "komşumuz", "kardeşim", "abim", "ablam", "ağabeyim",
      "kuzenim", "yeğenim", "oğlum", "kızım", "eşim", "sevgilim", "nişanlım", "dostum",
      "öğrencim", "öğrencimiz", "meslektaşım", "ortağım",
      "yazar", "şair", "ressam", "yönetmen", "oyuncu", "şarkıcı", "müzisyen",
      "futbolcu", "basketbolcu", "voleybolcu", "sporcu", "sanatçı", "gazeteci",
      "adı",
    )

    /** Lowercase media/work type words following a capitalized work/publication title ("Varlık dergisine", "Muhsin Bey filmini"). */
    val MEDIA_TYPE_STEMS: Set<String> = linkedSetOf(
      "dergi", "gazete", "roman", "kitap", "film", "dizi", "oyun", "şiir",
      "öykü", "hikâye", "hikaye", "eser", "albüm", "şarkı", "tablo", "opera",
    )

    /** Language names (always capitalized, NEVER take an apostrophe before suffixes: "Türkçeyi", "Almancaya", "Yunancanın"). */
    val LANGUAGE_NAMES: Set<String> = linkedSetOf(
      "türkçe", "almanca", "ingilizce", "fransızca", "ispanyolca", "italyanca", "portekizce",
      "rusça", "arapça", "farsça", "yunanca", "japonca", "çince", "korece", "moğolca",
      "türkmence", "gürcüce", "lazca", "osmanlıca", "latince", "sanskritçe", "felemenkçe",
      "hollandaca", "kürtçe", "ermenice", "azerice", "özbekçe", "kazakça", "kırgızca",
      "uygurca", "tatarca", "bulgarca", "sırpça", "hırvatça", "boşnakça", "arnavutça",
      "macarca", "çekçe", "slovakça", "slovence", "rumence", "isveççe", "norveççe", "danca",
      "fince", "izlandaca", "ukraynaca", "belarusça", "litvanca", "letonca", "estonca",
      "katalanca", "baskça", "galce", "irlandaca", "iskoçça", "ibranice", "hintçe", "urduca",
      "bengalce", "tayca", "vietnamca", "endonezce", "malayca", "svahilice", "amharca",
      "süryanice", "aramice", "kıptice", "akatça", "hititçe", "sümerce", "göktürkçe",
      "çağatayca", "kıpçakça", "oğuzca", "esperanto", "abazaca", "acemce", "çerkezce",
      "abhazca", "osetçe", "zazaca", "rumca", "pomakça", "gagavuzca", "yakutça", "çuvaşça",
      "tuvaca", "hakasça", "altayca", "başkurtça", "kumukça", "karaçayca", "nogayca",
      "karakalpakça", "peştuca", "tacikçe", "beluçça", "pencapça", "tamilce", "teluguca",
      "kannadaca", "malayalamca", "maratice", "güceratça", "nepalce", "sinhalaca", "birmanca",
      "khmerce", "laoca", "tagalogca", "endonezyaca", "maltaca", "afrikanca", "zuluca",
      "somalice", "hausaca", "yorubaca", "igboca",
    )

    /** Religion/sect/ideology derived proper nouns with Turkish derivational suffixes (-lIk/-lI/-cI) that strictly take NO apostrophe per TDK ("Hristiyanlıkta", "Müslümanlık"). */
    val NO_APOS_RELIGION_OR_DERIVED: Set<String> = linkedSetOf(
      "hristiyanlık", "müslümanlık", "yahudilik", "musevilik", "türklük", "osmanlılık",
      "atatürkçülük", "zerdüştlük", "protestanlık", "katoliklik", "ortodoksluk",
      "alevilik", "sünnilik", "şiilik", "hanefilik", "şafiilik", "osmanlıcılık", "türkçülük",
      "avrupalı", "asyalı", "afrikalı", "amerikalı", "anadolulu",
      "istanbullu", "ankaralı", "izmirli", "bursalı", "adanalı", "antalyalı", "konyalı",
      "trabzonlu", "rizeli", "erzurumlu", "diyarbakırlı", "eskişehirli", "tokatlı",
      "galatasaraylı", "fenerbahçeli", "beşiktaşlı", "trabzonsporlu",
    )

    /** Foreign/Arabic -izm/-iyet religion & movement names: capitalize without forcing apostrophe when joined ("hinduizmde" -> "Hinduizmde"),
     *  but NEVER strip an existing apostrophe ("İslamiyet'e", "Budizm'in", "Hinduizm'de" stay intact). */
    val OPTIONAL_APOS_ISM_IYET: Set<String> = linkedSetOf(
      "islamiyet", "hinduizm", "budizm", "taoizm", "şintoizm", "sihizm", "marksizm", "leninizm", "kemalizm",
    )

    /** Proper names whose own root ends in -lar/-ler (places, ranges) and therefore DO keep an apostrophe. */
    val PLURAL_PLACE_KEEP_APOS: Set<String> = linkedSetOf(
      "bağcılar", "avcılar", "adalar", "toroslar", "alpler", "balkanlar", "andlar",
      "himalayalar", "pireneler", "karpatlar", "kırklar", "atalar", "kavaklar",
      "ışıklar", "çınarlar", "kayalar", "konaklar", "sarılar", "yaylalar", "pınarlar",
      "taşlar", "kızıllar", "bayırlar", "kuzular", "doğular", "çamlar", "güller",
    )

    /** Proper names whose own root ends in -lı/-li/-lık/-ca/-ce and therefore DO keep an apostrophe. */
    val DERIV_LOOKING_KEEP_APOS: Set<String> = linkedSetOf(
      "denizli", "kocaeli", "tunceli", "kırklareli", "rumeli", "şişli", "aydınlı",
      "osmanlı", "selçuklu", "karamanlı", "mali", "şili", "bali", "kandilli", "tuzla",
      "ayvalık", "gemlik", "susurluk", "bilecik", "zonguldak", "karabük", "çankırı",
      "karaca", "çamlıca", "sütlüce", "büyükçekmece", "küçükçekmece", "kızılca", "yenice",
      "ali", "veli", "aslı", "nazlı", "ece", "tülay", "hüsnü", "şükrü", "binali", "hayali",
      "karaköy", "kadıköy", "bakırköy", "kayaköy", "urla", "muğla", "amasra",
    )

    /** Stems with inverse front-vowel harmony ("Kemal'e", "Cemal'in", "Hilal'e", "İhtilali", "Resul'e"). */
    private val INVERSE_FRONT_STEMS: Set<String> = linkedSetOf(
      "kemal", "cemal", "hilal", "bilal", "nihal", "zuhal", "hayal", "celal", "delal",
      "istiklal", "ihtilal", "resul", "kabil", "hal", "hâl", "saat", "kalp", "harf",
      "alkol", "rol", "gol", "sembol", "kontrol", "petrol", "protokol", "bandrol", "kabul",
      "usul", "meşgul", "makul", "mahsul", "kefil", "sefil", "nesil", "fasıl", "asıl",
    )


    fun isInstitutionHead(lowerStem: String, prevLower: String? = null): Boolean {
        if (lowerStem !in INSTITUTION_HEADS) return false
        if (lowerStem == "birliği" && prevLower == "avrupa") return false
        if (lowerStem == "federasyonu" && prevLower == "rusya") return false
        if (lowerStem == "dairesi" && prevLower == "kutup") return false
        if (lowerStem == "işleri" && prevLower == "elçilerin") return false
        return true
    }

    private val VOWEL_START_ANY = Js.re("^[aeıioöuü]")
    private val LIK_END = Js.re("l[ıiuü]k$")

    /** Joins stem + suffix when removing a wrong apostrophe, softening k/p/ç/t before a vowel when appropriate. */
    fun joinWithoutApostrophe(stem: String, suffix: String, isMorphWord: (String) -> Boolean): String {
        if (stem.isEmpty() || suffix.isEmpty() || !VOWEL_START_ANY.containsMatchIn(lowerTr(suffix))) {
            return stem + suffix
        }
        val last = lowerTr(stem.substring(stem.length - 1))
        val soft = when (last) {
            "k" -> "ğ"; "p" -> "b"; "ç" -> "c"; "t" -> "d"; else -> null
        }
        if (soft == null || stem.length < 4) return stem + suffix
        val plainJoined = stem + suffix
        val softJoined = stem.substring(0, stem.length - 1) + soft + suffix
        val lowPlain = lowerTr(plainJoined)
        val lowSoft = lowerTr(softJoined)
        if (last == "k" && LIK_END.containsMatchIn(lowerTr(stem))) {
            return softJoined
        }
        if (isMorphWord(lowSoft) && !isMorphWord(lowPlain)) {
            return softJoined
        }
        return plainJoined
    }

    private val NUMBER_UNIT_BLOCK: Set<String> = linkedSetOf(
        "cm", "mm", "km", "kg", "mg", "gr", "lt", "ml", "gb", "mb", "kb", "tb", "pb",
        "hz", "khz", "mhz", "ghz", "kw", "mw", "gw", "kwh", "ms", "dk", "sn", "sa",
        "tl", "usd", "eur", "px", "pt", "em", "rem", "vh", "vw", "bit", "fps", "rpm",
        "mp", "db", "mah", "cc", "st", "nd", "rd", "th", "am", "pm", "bc", "ad", "id",
        "d", "k", "g", "x", "m", "s", "h", "v", "w", "a", "b", "c", "e", "f", "l", "n", "p", "r", "t",
    )

    private class NumberPhonology(val lastV: String, val vowelFinal: Boolean, val voiceless: Boolean)

    private val LEADING_ZEROS = Js.re("^0+")

    private fun turkishNumberPhonology(numStr: String): NumberPhonology? {
        val digits = LEADING_ZEROS.replaceFirst(numStr, "").ifEmpty { "0" }
        val last1 = digits.substring(digits.length - 1)
        when (last1) {
            "1" -> return NumberPhonology("i", false, false)
            "2" -> return NumberPhonology("i", true, false)
            "3" -> return NumberPhonology("ü", false, true)
            "4" -> return NumberPhonology("ö", false, true)
            "5" -> return NumberPhonology("e", false, true)
            "6" -> return NumberPhonology("ı", true, false)
            "7" -> return NumberPhonology("i", true, false)
            "8" -> return NumberPhonology("i", false, false)
            "9" -> return NumberPhonology("u", false, false)
        }
        if (digits == "0") return NumberPhonology("ı", false, false)
        if (digits.endsWith("000000000")) return NumberPhonology("a", false, false)
        if (digits.endsWith("000000")) return NumberPhonology("o", false, false)
        if (digits.endsWith("000")) return NumberPhonology("i", false, false)
        if (digits.endsWith("00")) return NumberPhonology("ü", false, false)
        // JS digits.slice(-2, -1): "" for a one-character string.
        val tens = if (digits.length >= 2) digits.substring(digits.length - 2, digits.length - 1) else ""
        return when (tens) {
            "1" -> NumberPhonology("o", false, false)
            "2" -> NumberPhonology("i", true, false)
            "3" -> NumberPhonology("u", false, false)
            "4" -> NumberPhonology("ı", false, true)
            "5" -> NumberPhonology("i", true, false)
            "6" -> NumberPhonology("ı", false, true)
            "7" -> NumberPhonology("i", false, true)
            "8" -> NumberPhonology("e", false, false)
            "9" -> NumberPhonology("a", false, false)
            else -> null
        }
    }

    private val NUMBER_INFLECTION_RE =
        Js.re("^(?:[dt][ae]n?|[dt][ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?)?|l[ae]r(?:[dt][ae]n?|[dt][ae]ki|[aeıiuü]|[ıiuü]n)?|n?[ıiuü]n|y?[aeıiuü]|y?l[ae]|(?:[ıiuü]?nc[ıiuü])(?:s[ıiuü](?:n[aeıiuü]|nd[ae]n?)?|l[ae]r)?|[dt][ıiuü]r)$")
    private val YEAR_RE = Js.re("^(?:1[0-9]{3}|20[0-9]{2})$")
    private val HIGH_OR_LOW_VOWEL_START = Js.re("^[aeıiuü]")
    private val LA_NOT_LAR = Js.re("^l[ae](?:$|[^r])")
    private val N_NOT_C_OR_Y = Js.re("^(?:n(?!c)|y)")
    private val NCI_START = Js.re("^nc[ıiuü]")

    /** Fixes the suffix on a number ("1985te" -> "te" after an apostrophe, "1985'de" -> "te"); null when untouched/invalid. */
    fun fixNumberSuffix(numStr: String, rawSuffix: String, hadApostrophe: Boolean): String? {
        if (rawSuffix.isEmpty() || rawSuffix != lowerTr(rawSuffix)) return null
        if (!hadApostrophe && rawSuffix in NUMBER_UNIT_BLOCK) return null
        if (!hadApostrophe && rawSuffix.length == 1 && !YEAR_RE.containsMatchIn(numStr)) return null
        if (!NUMBER_INFLECTION_RE.containsMatchIn(rawSuffix)) return null
        val ph = turkishNumberPhonology(numStr) ?: return null
        val firstV = rawSuffix.firstOrNull { "aeıioöuü".indexOf(it) >= 0 }
        if (firstV != null && !followsHarmony(ph.lastV, firstV.toString())) return null
        if (ph.vowelFinal) {
            if (HIGH_OR_LOW_VOWEL_START.containsMatchIn(rawSuffix)) return null
            if (LA_NOT_LAR.containsMatchIn(rawSuffix)) return null
        } else {
            if (N_NOT_C_OR_Y.containsMatchIn(rawSuffix)) return null
            if (NCI_START.containsMatchIn(rawSuffix)) return null
        }
        var fixed = rawSuffix
        if (fixed.startsWith("d") && ph.voiceless) {
            fixed = "t" + fixed.substring(1)
        } else if (fixed.startsWith("t") && !ph.voiceless) {
            fixed = "d" + fixed.substring(1)
        }
        if (hadApostrophe && fixed == rawSuffix) return null
        return fixed
    }

    val NON_APOSTROPHE_SUFFIX_RE =
        Js.re("^(?:l[ae]r|l[ıiuü]k|l[ıiuü](?:k|l[ae]r|y?m[ıiuü]ş|y?d[ıiuü]|y?s[ae]|y?k[ae]n|y?[aeıiuü]|n[ıiuü]n|d[ae]n?|d[ae]ki|yl[ae]|d[ıiuü]r|$)|[cç][ae](?:l[ae]r|s[ıiuü]|d[ae]n?|d[ae]ki|n[ıiuü]n|y?[aeıiuü]|yl[ae]|d[ıiuü]r|$)|[cç][ıiuü](?:l[ıiuü]k|l[ae]r|s[ıiuü]|d[ae]n?|d[ae]ki|n[ıiuü]n|y?[aeıiuü]|yl[ae]|d[ıiuü]r|$)|s[ae]l|s[ıiuü]z)")

    val PROPER_INFLECTIONAL_SUFFIX_RE =
        Js.re("^(?:(?:[ıiuü]m(?:[ıiuü]z)?|m[ıiuü]z|[ıiuü]n(?:[ıiuü]z)?|n[ıiuü]z)(?:[dt][ae]n?|[dt][ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?)?|[aeıiuü]|[ıiuü]n|l[ae])?|s[ıiuü](?:n[dt][ae]n?|n[dt][ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?)?|n[aeıiuü]|n[ıiuü]n|yl[ae])?|[ıiuü](?:n[dt][ae]n?|n[dt][ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?)?|n[aeıiuü]|n[ıiuü]n|yl[ae])|[dt][ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?|n[aeıiuü]|n[dt][ae]n?|n[ıiuü]n)?|n?[ıiuü]nki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?|n[aeıiuü]|n[dt][ae]n?|n[ıiuü]n)?|n?[ıiuü]n|[dt][ae]n?|y?l[ae](?:yd[ıiuü][mk]?|ym[ıiuü]ş[ıiuü]?[mn]?|ys[ae][mk]?)?|y?[aeıiuü]|[dt][ıiuü]r|yd[ıiuü][mnk]?|ym[ıiuü]ş|ys[ae]|yken|s[ıiuü]n[ıiuü]z|s[ıiuü]n|y[ıiuü]m|y[ıiuü]z)$")

    val HEAD_SUFFIX_RE =
        Js.re("^(?:n[ıiuü]n|nd[ae]n?|nd[ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?)?|n[aeıiuü]|yl[ae]|d[ae]n?|d[ae]ki|y[aeıiuü]|d[ıiuü]r|yd[ıiuü]|ym[ıiuü]ş|ys[ae])$")

    val NO_APOS_PROPER_SUFFIX_RE =
        Js.re("^(?:(?:l[ae]r)?(?:(?:[ıiuü]m(?:[ıiuü]z)?|[ıiuü]n(?:[ıiuü]z)?|s?[ıiuü])(?:n?[dt][ae]n?|n?[dt][ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?)?|n?[aeıiuü]|n[ıiuü]n|y?l[ae])?|[dt][ae]ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?|n[aeıiuü]|n[dt][ae]n?|n[ıiuü]n)?|n?[ıiuü]nki(?:l[ae]r)?|n?[ıiuü]n|[dt][ae]n?|y?l[ae]|y?[aeıiuü]|[dt][ıiuü]r|y?d[ıiuü]|y?m[ıiuü]ş|y?s[ae]|y?ken)?)$")

    private val VOWEL_RE = Js.re("[aeıioöuüâîû]")
    private val VOWEL_FINAL_RE = Js.re("[aeıioöuüâîû]$")

    fun isInverseFrontStem(stem: String): Boolean {
        if (stem in INVERSE_FRONT_STEMS) return true
        // JS stem.slice(-5): the whole string when shorter.
        if (stem.endsWith("al") && stem.substring(maxOf(0, stem.length - 5)) in INVERSE_FRONT_STEMS) return true
        return false
    }

    private val P3SG_HEAD_SUFFIX_START = Js.re("^(?:n[ıiuü]n|nd[ae]n?|nd[ae]ki|n[aeıiuü]|yl[ae]|d[ıiuü]r|yd[ıiuü]|ym[ıiuü]ş|ys[ae])")
    private val LA_LAY_START = Js.re("^l[ae](?:$|y)")
    private val HIGH_M_START = Js.re("^[ıiuü]m")
    private val BUFFER_START = Js.re("^(?:n|y|s[ıiuü]|m[ıiuü]z)")
    private val LAR_START = Js.re("^l[ae]r")

    /** Whether [suffix] phonologically attaches to [stem]; acronyms relax harmony. */
    fun isPhonologicallyValidProperSuffix(stem: String, suffix: String, acronym: Boolean = false, p3sgHead: Boolean = false): Boolean {
        if (suffix.isEmpty()) return false
        if (acronym) {
            return PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suffix) || LAR_START.containsMatchIn(suffix)
        }
        val vowelFinal = VOWEL_FINAL_RE.containsMatchIn(stem)
        if (p3sgHead && vowelFinal) {
            if (!P3SG_HEAD_SUFFIX_START.containsMatchIn(suffix)) return false
        } else {
            if (vowelFinal) {
                if (HIGH_OR_LOW_VOWEL_START.containsMatchIn(suffix) && !stem.endsWith("e")) return false
                if (LA_LAY_START.containsMatchIn(suffix)) return false
                if (HIGH_M_START.containsMatchIn(suffix)) return false
                if (suffix.startsWith("t")) return false
            } else {
                if (BUFFER_START.containsMatchIn(suffix)) return false
                if (suffix.startsWith("d") && isVoicelessFinal(stem)) return false
                if (suffix.startsWith("t") && !isVoicelessFinal(stem)) return false
            }
        }
        val firstV = suffix.firstOrNull { "aeıioöuü".indexOf(it) >= 0 }?.toString()
        if (firstV != null) {
            if (isInverseFrontStem(stem)) {
                val lv = lastVowel(stem)
                val round = lv == "o" || lv == "u" || lv == "ö" || lv == "ü"
                if (firstV == "a" || firstV == "e") {
                    if (firstV != "e") return false
                } else {
                    val want = if (round) "ü" else "i"
                    if (firstV != want && !followsHarmony(stem, firstV)) return false
                }
            } else if (!followsHarmony(stem, firstV)) {
                return false
            }
        }
        var check = suffix
        val kiIdx = check.indexOf("ki")
        if (kiIdx != -1) check = check.substring(0, kiIdx)
        if (check.endsWith("ken")) check = check.substring(0, check.length - 3)
        var prev = if (isInverseFrontStem(stem)) "e" else (lastVowel(stem) ?: "e")
        for (i in check.indices) {
            val ch = check[i]
            if ("aeıioöuü".indexOf(ch) >= 0) {
                if (i > 0 && !followsHarmony(prev, ch.toString())) return false
                prev = ch.toString()
            }
        }
        return true
    }

    /** Restores ASCII-stripped vowels in a suffix to harmonize with [stem]; null when it cannot. */
    fun harmonizeAsciiSuffix(stem: String, rawSuffix: String, p3sgHead: Boolean = false): String? {
        if (rawSuffix.isEmpty()) return null
        val suffixRe = if (p3sgHead) HEAD_SUFFIX_RE else PROPER_INFLECTIONAL_SUFFIX_RE
        if (suffixRe.containsMatchIn(rawSuffix) && isPhonologicallyValidProperSuffix(stem, rawSuffix, p3sgHead = p3sgHead)) return rawSuffix
        val keepKi = rawSuffix.indexOf("ki")
        val head = if (keepKi != -1) rawSuffix.substring(0, keepKi) else rawSuffix
        val tail = if (keepKi != -1) rawSuffix.substring(keepKi) else ""
        val lv = (if (isInverseFrontStem(stem)) "e" else lastVowel(stem)) ?: return null
        val isBack = "aıouâû".contains(lv)
        var prevBack = isBack
        var prevRound = "ouöüû".contains(lv)
        val out = StringBuilder()
        for (i in head.indices) {
            var ch = head[i]
            if (ch == 'i' && prevBack) {
                ch = if (prevRound) 'u' else 'ı'
            } else if (ch == 'u' && !prevBack) {
                ch = 'ü'
            } else if (ch == 's' && i == head.length - 1 && i >= 2 &&
                (out.endsWith("mı") || out.endsWith("mi") || out.endsWith("mu") || out.endsWith("mü"))
            ) {
                ch = 'ş'
            }
            out.append(ch)
            if ("aeıioöuü".indexOf(ch) >= 0) {
                prevBack = "aıou".indexOf(ch) >= 0
                prevRound = "ouöü".indexOf(ch) >= 0
            }
        }
        val cand = out.toString() + tail
        if (cand != rawSuffix && PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(cand) &&
            isPhonologicallyValidProperSuffix(stem, cand, p3sgHead = p3sgHead)
        ) {
            return cand
        }
        return null
    }

    private val KINSHIP_REST =
        Js.re("^(?:m(?:[aeıiuü]|d[ae]n?|[ıiuü]n|l[ae]|l[ae]r(?:[aeıiuü]|[ıiuü]n|d[ae]n?)?)?|n(?:[aeıiuü]|d[ae]n?|[ıiuü]n)?|s?[ıiuü](?:n[aeıiuü]|nd[ae]n?|n[ıiuü]n|yl[ae])?|y?[aeıiuü]|d[ae]n?|y?l[ae]|l[ae]r)?$")

    fun isKinshipWord(lower: String): Boolean {
        for (k in KINSHIP_STEMS) {
            if (lower == k) return true
            if (lower.startsWith(k) && lower.length > k.length && lower.length <= k.length + 7) {
                val rest = lower.substring(k.length)
                if (KINSHIP_REST.containsMatchIn(rest)) return true
            }
        }
        return false
    }

    private val MEDIA_REST =
        Js.re("^(?:s?[ıiuü](?:n[aeıiuü]|nd[ae]n?|n[ıiuü]n|yl[ae])?|l[ae]r(?:[ıiuü]n?[aeıiuü]?|d[ae]n?)?|[dt][ae]n?|y?[aeıiuü]|n?[ıiuü]n|y?l[ae])$")

    fun isMediaTypeWord(lower: String): Boolean {
        for (m in MEDIA_TYPE_STEMS) {
            val softened = if (m.endsWith("p")) m.substring(0, m.length - 1) + "b" else m
            if (lower == m) return true
            for (base in if (m == softened) listOf(m) else listOf(m, softened)) {
                if (lower.startsWith(base) && lower.length > base.length && lower.length <= base.length + 7) {
                    val rest = lower.substring(base.length)
                    if (MEDIA_REST.containsMatchIn(rest)) return true
                }
            }
        }
        return false
    }

    /** Capitalizes the first character the Turkish way. */
    fun capTr(word: String): String = if (word.isEmpty()) word else upperTr(word.substring(0, 1)) + word.substring(1)

    fun foldTurkish(word: String): String {
        val lower = lowerTr(word)
        val sb = StringBuilder(lower.length)
        for (c in lower) {
            sb.append(
                when (c) {
                    'ç' -> 'c'; 'ğ' -> 'g'; 'ı' -> 'i'; 'ö' -> 'o'; 'ş' -> 's'; 'ü' -> 'u'; 'â' -> 'a'; 'î' -> 'i'; 'û' -> 'u'
                    else -> c
                },
            )
        }
        return sb.toString()
    }

    private val POSSESSIVE_PLURAL_START = Js.re("^(?:[ıiuü]m|m[ıiuü]z|l[ae]r|s[ıiuü])")

    private fun splitTitle(lower: String, set: Set<String>): HeadSplit? {
        val apos = lower.indexOf('\'')
        if (apos > 0) {
            val stem = lower.substring(0, apos)
            val suffix = lower.substring(apos + 1)
            if (stem in set &&
                PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suffix) &&
                !POSSESSIVE_PLURAL_START.containsMatchIn(suffix) &&
                isPhonologicallyValidProperSuffix(stem, suffix)
            ) {
                return HeadSplit(stem, capTr(stem), suffix, true)
            }
            return null
        }
        for (h in set) {
            if (lower == h) return HeadSplit(h, capTr(h), "", false)
            if (lower.startsWith(h) && lower.length > h.length) {
                val suffix = lower.substring(h.length)
                if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suffix) &&
                    !POSSESSIVE_PLURAL_START.containsMatchIn(suffix) &&
                    isPhonologicallyValidProperSuffix(h, suffix)
                ) {
                    return HeadSplit(h, capTr(h), suffix, false)
                }
            }
        }
        return null
    }

    /** A bare or suffixed honorific ("bey", "beyde", "hanım'ın"). */
    fun splitHonorific(lower: String): HeadSplit? = splitTitle(lower, POST_HONORIFICS)

    /** A post-nominal title ("hoca", "usta", ...) + optional suffix. */
    fun splitPostTitle(lower: String): HeadSplit? = splitTitle(lower, POST_TITLES_WITH_APOS)

    /** An institution/geo/state/event head word + optional suffix ("üniversitesinde" -> "üniversitesi" + "nde"). */
    fun splitHeadWord(lower: String, headSet: Set<String>): HeadSplit? {
        val apos = lower.indexOf('\'')
        if (apos > 0) {
            val stem = lower.substring(0, apos)
            val suffix = lower.substring(apos + 1)
            if (stem in headSet && (HEAD_SUFFIX_RE.containsMatchIn(suffix) || PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suffix))) {
                return HeadSplit(stem, stem, suffix, true)
            }
            return null
        }
        if (lower in headSet) return HeadSplit(lower, lower, "", false)
        for (cut in lower.length - 1 downTo 3) {
            val stem = lower.substring(0, cut)
            if (stem !in headSet) continue
            val suffix = lower.substring(cut)
            val vowelFinal = VOWEL_FINAL_RE.containsMatchIn(stem)
            val ok = if (vowelFinal) {
                HEAD_SUFFIX_RE.containsMatchIn(suffix) && isPhonologicallyValidProperSuffix(stem, suffix, p3sgHead = true)
            } else {
                PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suffix) && isPhonologicallyValidProperSuffix(stem, suffix)
            }
            if (ok) return HeadSplit(stem, stem, suffix, false)
        }
        return null
    }

    /** A month or weekday + optional suffix ("aralıka" -> "aralık" + "a"). */
    fun splitCalendarWord(lower: String, set: Set<String>): StemSplit? {
        val apos = lower.indexOf('\'')
        if (apos > 0) {
            val stem = lower.substring(0, apos)
            val suffix = lower.substring(apos + 1)
            if (stem in set && PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suffix)) {
                return StemSplit(stem, suffix, true)
            }
            return null
        }
        if (lower in set) return StemSplit(lower, "", false)
        for (stem in set) {
            if (!lower.startsWith(stem) || lower.length <= stem.length) continue
            val suffix = lower.substring(stem.length)
            if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suffix) && isPhonologicallyValidProperSuffix(stem, suffix)) {
                return StemSplit(stem, suffix, false)
            }
        }
        return null
    }

    val TITLE_CONJUNCTIONS: Set<String> = linkedSetOf("ve", "ile", "ya", "veya", "yahut", "da", "de", "ki", "mi", "mı", "mu", "mü")

    fun hasVowel(s: String): Boolean = VOWEL_RE.containsMatchIn(s)

    /** Canonical multi-word holidays, special days, events/eras, institutions and works. */
    val CANONICAL_PHRASES: List<CanonicalPhrase> = listOf(
        // Holidays & special days (WITH apostrophe on suffixes)
        CanonicalPhrase("Cumhuriyet Bayramı", true, null),
        CanonicalPhrase("Zafer Bayramı", true, null),
        CanonicalPhrase("Ramazan Bayramı", true, null),
        CanonicalPhrase("Kurban Bayramı", true, null),
        CanonicalPhrase("Şeker Bayramı", true, null),
        CanonicalPhrase("Gençlik ve Spor Bayramı", true, null),
        CanonicalPhrase("Ulusal Egemenlik ve Çocuk Bayramı", true, null),
        CanonicalPhrase("Atatürk'ü Anma, Gençlik ve Spor Bayramı", true, null),
        CanonicalPhrase("Atatürk'ü Anma Gençlik ve Spor Bayramı", true, null),
        CanonicalPhrase("Demokrasi ve Millî Birlik Günü", true, null),
        CanonicalPhrase("Emek ve Dayanışma Günü", true, null),
        CanonicalPhrase("İşçi Bayramı", true, null),
        CanonicalPhrase("Kabotaj Bayramı", true, null),
        CanonicalPhrase("Denizcilik ve Kabotaj Bayramı", true, null),
        CanonicalPhrase("Öğretmenler Günü", true, "day"),
        CanonicalPhrase("Anneler Günü", true, "day"),
        CanonicalPhrase("Babalar Günü", true, "day"),
        CanonicalPhrase("Gaziler Günü", true, null),
        CanonicalPhrase("Şehitler Günü", true, null),
        CanonicalPhrase("Kadınlar Günü", true, "day"),
        CanonicalPhrase("Dünya Kadınlar Günü", true, null),
        CanonicalPhrase("Dünya Tiyatro Günü", true, null),
        CanonicalPhrase("Dünya Çevre Günü", true, null),
        CanonicalPhrase("Dünya Sağlık Günü", true, null),
        CanonicalPhrase("Dünya Barış Günü", true, null),
        CanonicalPhrase("Dünya Çocuk Günü", true, null),
        CanonicalPhrase("Dünya Kitap Günü", true, null),
        CanonicalPhrase("Dünya Su Günü", true, null),
        CanonicalPhrase("İnsan Hakları Günü", true, null),
        CanonicalPhrase("Sevgililer Günü", true, "day"),
        CanonicalPhrase("Şükran Günü", true, null),
        CanonicalPhrase("Cadılar Bayramı", true, null),
        CanonicalPhrase("Aşure Günü", true, null),
        CanonicalPhrase("Tıp Bayramı", true, null),
        CanonicalPhrase("Nevruz Bayramı", true, null),
        CanonicalPhrase("Kadir Gecesi", true, null),
        CanonicalPhrase("Miraç Kandili", true, null),
        CanonicalPhrase("Regaip Kandili", true, null),
        CanonicalPhrase("Berat Kandili", true, null),
        CanonicalPhrase("Mevlit Kandili", true, null),
        // Historical events, wars, revolutions, eras, treaties (WITH apostrophe)
        CanonicalPhrase("Kurtuluş Savaşı", true, null),
        CanonicalPhrase("Millî Mücadele", true, null),
        CanonicalPhrase("Millî Mücadele Dönemi", true, null),
        CanonicalPhrase("Cumhuriyet Dönemi", true, null),
        CanonicalPhrase("Büyük Taarruz", true, null),
        CanonicalPhrase("Birinci Dünya Savaşı", true, null),
        CanonicalPhrase("İkinci Dünya Savaşı", true, null),
        CanonicalPhrase("I. Dünya Savaşı", true, null),
        CanonicalPhrase("II. Dünya Savaşı", true, null),
        CanonicalPhrase("Birinci İnönü Savaşı", true, null),
        CanonicalPhrase("İkinci İnönü Savaşı", true, null),
        CanonicalPhrase("I. İnönü Savaşı", true, null),
        CanonicalPhrase("II. İnönü Savaşı", true, null),
        CanonicalPhrase("Başkomutanlık Meydan Muharebesi", true, null),
        CanonicalPhrase("Dumlupınar Meydan Muharebesi", true, null),
        CanonicalPhrase("Çanakkale Savaşı", true, null),
        CanonicalPhrase("Çanakkale Zaferi", true, null),
        CanonicalPhrase("Kore Savaşı", true, null),
        CanonicalPhrase("Kırım Savaşı", true, null),
        CanonicalPhrase("Mohaç Savaşı", true, null),
        CanonicalPhrase("Malazgirt Savaşı", true, null),
        CanonicalPhrase("Malazgirt Meydan Muharebesi", true, null),
        CanonicalPhrase("Sakarya Meydan Muharebesi", true, null),
        CanonicalPhrase("Preveze Deniz Savaşı", true, null),
        CanonicalPhrase("İnebahtı Deniz Savaşı", true, null),
        CanonicalPhrase("Balkan Savaşları", true, null),
        CanonicalPhrase("Trablusgarp Savaşı", true, null),
        CanonicalPhrase("Soğuk Savaş", true, null),
        CanonicalPhrase("Yüz Yıl Savaşları", true, null),
        CanonicalPhrase("Otuz Yıl Savaşları", true, null),
        CanonicalPhrase("Yedi Yıl Savaşları", true, null),
        CanonicalPhrase("Haçlı Seferleri", true, null),
        CanonicalPhrase("Sanayi Devrimi", true, null),
        CanonicalPhrase("Fransız İhtilali", true, null),
        CanonicalPhrase("Fransız Devrimi", true, null),
        CanonicalPhrase("Ekim Devrimi", true, null),
        CanonicalPhrase("Harf İnkılabı", true, null),
        CanonicalPhrase("Harf Devrimi", true, null),
        CanonicalPhrase("Kavimler Göçü", true, null),
        CanonicalPhrase("Fetret Devri", true, null),
        CanonicalPhrase("Lale Devri", true, null),
        CanonicalPhrase("Tanzimat Dönemi", true, null),
        CanonicalPhrase("Tanzimat Fermanı", true, null),
        CanonicalPhrase("Islahat Fermanı", true, null),
        CanonicalPhrase("Meşrutiyet Dönemi", true, null),
        CanonicalPhrase("Birinci Meşrutiyet", true, null),
        CanonicalPhrase("İkinci Meşrutiyet", true, null),
        CanonicalPhrase("Eski Çağ", true, "era"),
        CanonicalPhrase("İlk Çağ", true, "era"),
        CanonicalPhrase("Orta Çağ", true, null),
        CanonicalPhrase("Yeni Çağ", true, "era"),
        CanonicalPhrase("Yakın Çağ", true, "era"),
        CanonicalPhrase("Aydınlanma Çağı", true, null),
        CanonicalPhrase("Taş Devri", true, null),
        CanonicalPhrase("Cilalı Taş Devri", true, null),
        CanonicalPhrase("Yontma Taş Devri", true, null),
        CanonicalPhrase("Bakır Çağı", true, null),
        CanonicalPhrase("Tunç Çağı", true, null),
        CanonicalPhrase("Demir Çağı", true, null),
        CanonicalPhrase("Maden Çağı", true, null),
        CanonicalPhrase("Lozan Antlaşması", true, null),
        CanonicalPhrase("Lozan Barış Antlaşması", true, null),
        CanonicalPhrase("Mondros Ateşkes Antlaşması", true, null),
        CanonicalPhrase("Sevr Antlaşması", true, null),
        CanonicalPhrase("Mudanya Ateşkes Antlaşması", true, null),
        CanonicalPhrase("Karlofça Antlaşması", true, null),
        CanonicalPhrase("Küçük Kaynarca Antlaşması", true, null),
        CanonicalPhrase("Montrö Boğazlar Sözleşmesi", true, null),
        CanonicalPhrase("Amasya Genelgesi", true, null),
        CanonicalPhrase("Erzurum Kongresi", true, null),
        CanonicalPhrase("Sivas Kongresi", true, null),
        CanonicalPhrase("Büyük Buhran", true, null),
        CanonicalPhrase("Coğrafi Keşifler", true, null),
        // Established directional regions & territories (WITH apostrophe)
        CanonicalPhrase("Batı Anadolu", true, null),
        CanonicalPhrase("Doğu Anadolu", true, null),
        CanonicalPhrase("İç Anadolu", true, null),
        CanonicalPhrase("Güneydoğu Anadolu", true, null),
        CanonicalPhrase("Doğu Karadeniz", true, null),
        CanonicalPhrase("Batı Karadeniz", true, null),
        CanonicalPhrase("Batı Trakya", true, null),
        CanonicalPhrase("Doğu Trakya", true, null),
        CanonicalPhrase("Kuzey Kıbrıs", true, null),
        CanonicalPhrase("Güney Kıbrıs", true, null),
        CanonicalPhrase("Orta Doğu", true, null),
        CanonicalPhrase("Kuzey İrlanda", true, null),
        CanonicalPhrase("Batı Şeria", true, null),
        CanonicalPhrase("Batı Sahra", true, null),
        // Geographic, monument & landmark phrases (WITH apostrophe)
        CanonicalPhrase("Kaz Dağları", true, null),
        CanonicalPhrase("Toros Dağları", true, null),
        CanonicalPhrase("Kaçkar Dağları", true, null),
        CanonicalPhrase("Ağrı Dağı", true, null),
        CanonicalPhrase("Erciyes Dağı", true, null),
        CanonicalPhrase("Nemrut Dağı", true, null),
        CanonicalPhrase("Tuz Gölü", true, null),
        CanonicalPhrase("Van Gölü", true, null),
        CanonicalPhrase("Beyşehir Gölü", true, null),
        CanonicalPhrase("Eğirdir Gölü", true, null),
        CanonicalPhrase("İznik Gölü", true, null),
        CanonicalPhrase("Sapanca Gölü", true, null),
        CanonicalPhrase("Abant Gölü", true, null),
        CanonicalPhrase("Salda Gölü", true, null),
        CanonicalPhrase("Manyas Gölü", true, null),
        CanonicalPhrase("Atlas Okyanusu", true, null),
        CanonicalPhrase("Büyük Okyanus", true, null),
        CanonicalPhrase("Hint Okyanusu", true, null),
        CanonicalPhrase("Kızıl Deniz", true, null),
        CanonicalPhrase("Ölü Deniz", true, null),
        CanonicalPhrase("Marmara Bölgesi", true, null),
        CanonicalPhrase("Ege Bölgesi", true, null),
        CanonicalPhrase("Akdeniz Bölgesi", true, null),
        CanonicalPhrase("Karadeniz Bölgesi", true, null),
        CanonicalPhrase("İç Anadolu Bölgesi", true, null),
        CanonicalPhrase("Doğu Anadolu Bölgesi", true, null),
        CanonicalPhrase("Güneydoğu Anadolu Bölgesi", true, null),
        CanonicalPhrase("Göller Bölgesi", true, null),
        CanonicalPhrase("Topkapı Sarayı", true, null),
        CanonicalPhrase("Dolmabahçe Sarayı", true, null),
        CanonicalPhrase("Çırağan Sarayı", true, null),
        CanonicalPhrase("Beylerbeyi Sarayı", true, null),
        CanonicalPhrase("İshak Paşa Sarayı", true, null),
        CanonicalPhrase("Çankaya Köşkü", true, null),
        CanonicalPhrase("Rumeli Hisarı", true, null),
        CanonicalPhrase("Anadolu Hisarı", true, null),
        CanonicalPhrase("Galata Kulesi", true, null),
        CanonicalPhrase("Kız Kulesi", true, null),
        CanonicalPhrase("Boğaziçi Köprüsü", true, null),
        CanonicalPhrase("Fatih Sultan Mehmet Köprüsü", true, null),
        CanonicalPhrase("Yavuz Sultan Selim Köprüsü", true, null),
        CanonicalPhrase("Osmangazi Köprüsü", true, null),
        CanonicalPhrase("Mısır Çarşısı", true, null),
        CanonicalPhrase("Sümela Manastırı", true, null),
        CanonicalPhrase("Haydarpaşa Garı", true, null),
        CanonicalPhrase("Sirkeci Garı", true, null),
        CanonicalPhrase("Ankara Garı", true, null),
        CanonicalPhrase("Sabiha Gökçen Havalimanı", true, null),
        CanonicalPhrase("İstanbul Havalimanı", true, null),
        CanonicalPhrase("Esenboğa Havalimanı", true, null),
        CanonicalPhrase("Atatürk Havalimanı", true, null),
        CanonicalPhrase("Kıbrıs Şehitleri Caddesi", true, null),
        CanonicalPhrase("Gazi Mustafa Kemal Bulvarı", true, null),
        CanonicalPhrase("İstiklal Caddesi", true, null),
        CanonicalPhrase("Bağdat Caddesi", true, null),
        CanonicalPhrase("Taksim Meydanı", true, null),
        CanonicalPhrase("Kızılay Meydanı", true, null),
        CanonicalPhrase("Maçka Parkı", true, null),
        CanonicalPhrase("Gülhane Parkı", true, null),
        CanonicalPhrase("Yıldız Parkı", true, null),
        CanonicalPhrase("Gençlik Parkı", true, null),
        CanonicalPhrase("Kocatepe Camisi", true, null),
        CanonicalPhrase("Sultanahmet Camisi", true, null),
        CanonicalPhrase("Süleymaniye Camisi", true, null),
        CanonicalPhrase("Selimiye Camisi", true, null),
        CanonicalPhrase("Dara Antik Kenti", true, null),
        CanonicalPhrase("Efes Antik Kenti", true, null),
        CanonicalPhrase("Rio de Janeiro", true, null),
        CanonicalPhrase("Avrupa Birliği", true, null),
        CanonicalPhrase("Resmî Gazete", true, null),
        // Iconic literary works & films (WITH apostrophe; everyday-word titles require literary/media context!)
        CanonicalPhrase("Sinekli Bakkal", true, "work"),
        CanonicalPhrase("İnce Memed", true, "work"),
        CanonicalPhrase("Benim Adım Kırmızı", true, "work"),
        CanonicalPhrase("Küçük Prens", true, "work"),
        CanonicalPhrase("Selvi Boylum Al Yazmalım", true, "work"),
        CanonicalPhrase("Beyaz Kale", true, "work"),
        CanonicalPhrase("Kürk Mantolu Madonna", true, "work"),
        CanonicalPhrase("Saatleri Ayarlama Enstitüsü", true, "work"),
        CanonicalPhrase("Hanımın Çiftliği", true, "work"),
        CanonicalPhrase("Kurtlar Vadisi", true, "work"),
        CanonicalPhrase("Ölü Ozanlar Derneği", true, "work"),
        CanonicalPhrase("Aşk-ı Memnu", true, null),
        CanonicalPhrase("Suç ve Ceza", true, "work"),
        CanonicalPhrase("Savaş ve Barış", true, "work"),
        CanonicalPhrase("Karamazov Kardeşler", true, null),
        CanonicalPhrase("Kuyucaklı Yusuf", true, null),
        CanonicalPhrase("Mai ve Siyah", true, "work"),
        CanonicalPhrase("Araba Sevdası", true, "work"),
        CanonicalPhrase("Dokuzuncu Hariciye Koğuşu", true, null),
        CanonicalPhrase("Kara Kitap", true, "work"),
        CanonicalPhrase("Masumiyet Müzesi", true, "work"),
        CanonicalPhrase("Aylak Adam", true, "work"),
        CanonicalPhrase("Anayurt Oteli", true, "work"),
        CanonicalPhrase("Puslu Kıtalar Atlası", true, "work"),
        CanonicalPhrase("Kırmızı Saçlı Kadın", true, "work"),
        CanonicalPhrase("Leyla ile Mecnun", true, "work"),
        CanonicalPhrase("Hababam Sınıfı", true, null),
        CanonicalPhrase("Muhsin Bey", true, null),
        CanonicalPhrase("Devlet Ana", true, "work"),
        CanonicalPhrase("Yılanların Öcü", true, "work"),
        CanonicalPhrase("Üç İstanbul", true, null),
        CanonicalPhrase("Ağrı Dağı Efsanesi", true, null),
        CanonicalPhrase("Yaprak Dökümü", true, "work"),
        CanonicalPhrase("Yeşil Gece", true, "work"),
        CanonicalPhrase("Kiralık Konak", true, "work"),
        CanonicalPhrase("Sodom ve Gomore", true, null),
        CanonicalPhrase("Ateşten Gömlek", true, "work"),
        CanonicalPhrase("Vurun Kahpeye", true, "work"),
        CanonicalPhrase("Handan", true, "work"),
        CanonicalPhrase("Acımak", true, "work"),
        CanonicalPhrase("Dudaktan Kalbe", true, "work"),
        CanonicalPhrase("Fatih-Harbiye", true, null),
        CanonicalPhrase("Matmazel Noraliya'nın Koltuğu", true, null),
        CanonicalPhrase("Ayaşlı ve Kiracıları", true, null),
        CanonicalPhrase("Aganta Burina Burinata", true, null),
        CanonicalPhrase("İçimizdeki Şeytan", true, "work"),
        CanonicalPhrase("Esir Şehrin İnsanları", true, "work"),
        CanonicalPhrase("Yorgun Savaşçı", true, "work"),
        CanonicalPhrase("Hakkâri'de Bir Mevsim", true, null),
        CanonicalPhrase("Fikrimin İnce Gülü", true, "work"),
        CanonicalPhrase("Bir Düğün Gecesi", true, "work"),
        CanonicalPhrase("Korkuyu Beklerken", true, "work"),
        CanonicalPhrase("Lüzumsuz Adam", true, "work"),
        CanonicalPhrase("Sırça Köşk", true, "work"),
        CanonicalPhrase("Dede Korkut Hikâyeleri", true, null),
        CanonicalPhrase("Kutadgu Bilig", true, null),
        CanonicalPhrase("İstiklal Marşı", true, null),
        CanonicalPhrase("Keşanlı Ali Destanı", true, null),
        CanonicalPhrase("Susuz Yaz", true, "work"),
        CanonicalPhrase("Kış Uykusu", true, "work"),
        CanonicalPhrase("Bir Zamanlar Anadolu'da", true, null),
        CanonicalPhrase("Ahlat Ağacı", true, "work"),
        CanonicalPhrase("Babam ve Oğlum", true, "work"),
        CanonicalPhrase("Tosun Paşa", true, null),
        CanonicalPhrase("Süt Kardeşler", true, "work"),
        CanonicalPhrase("Kapıcılar Kralı", true, "work"),
        CanonicalPhrase("Çöpçüler Kralı", true, "work"),
        CanonicalPhrase("Neşeli Günler", true, "work"),
        CanonicalPhrase("Mona Lisa", true, null),
        CanonicalPhrase("Kaplumbağa Terbiyecisi", true, "work"),
        CanonicalPhrase("Yıldızlı Gece", true, "work"),
        CanonicalPhrase("Son Akşam Yemeği", true, "work"),
        CanonicalPhrase("Felatun Bey ile Rakım Efendi", true, null),
        CanonicalPhrase("Taaşşuk-ı Talat ve Fitnat", true, null),
        CanonicalPhrase("Kuyruklu Yıldız Altında Bir İzdivaç", true, null),
        CanonicalPhrase("Vatan yahut Silistre", true, null),
        CanonicalPhrase("Bereketli Topraklar Üzerinde", true, "work"),
        CanonicalPhrase("Orta Direk", true, "work"),
        CanonicalPhrase("Yer Demir Gök Bakır", true, "work"),
        CanonicalPhrase("Ölmez Otu", true, "work"),
        CanonicalPhrase("Yılanı Öldürseler", true, "work"),
        CanonicalPhrase("Tehlikeli Oyunlar", true, "work"),
        CanonicalPhrase("Sevgili Arsız Ölüm", true, "work"),
        CanonicalPhrase("Cevdet Bey ve Oğulları", true, null),
        CanonicalPhrase("Sessiz Ev", true, "work"),
        CanonicalPhrase("Yeni Hayat", true, "work"),
        CanonicalPhrase("Kafamda Bir Tuhaflık", true, "work"),
        CanonicalPhrase("Veba Geceleri", true, "work"),
        CanonicalPhrase("Memleket Hikâyeleri", true, "work"),
        CanonicalPhrase("Gurbet Hikâyeleri", true, "work"),
        CanonicalPhrase("Son Kuşlar", true, "work"),
        CanonicalPhrase("Memleketimden İnsan Manzaraları", true, "work"),
        CanonicalPhrase("Bülbülü Öldürmek", true, "work"),
        CanonicalPhrase("Hayvan Çiftliği", true, "work"),
        CanonicalPhrase("Yüzüklerin Efendisi", true, null),
        CanonicalPhrase("Küçük Kadınlar", true, "work"),
        CanonicalPhrase("Don Kişot", true, null),
        CanonicalPhrase("İlahi Komedya", true, null),
        CanonicalPhrase("Genç Werther'in Acıları", true, null),
        CanonicalPhrase("Romeo ve Juliet", true, null),
        CanonicalPhrase("Venedik Taciri", true, null),
        CanonicalPhrase("Kral Lear", true, null),
        CanonicalPhrase("Bir Yaz Gecesi Rüyası", true, "work"),
        CanonicalPhrase("Yeraltından Notlar", true, "work"),
        CanonicalPhrase("İnsan Ne ile Yaşar", true, "work"),
        CanonicalPhrase("Vişne Bahçesi", true, "work"),
        CanonicalPhrase("Üç Kız Kardeş", true, "work"),
        CanonicalPhrase("Notre Dame'ın Kamburu", true, null),
        CanonicalPhrase("Üç Silahşorlar", true, null),
        CanonicalPhrase("Goriot Baba", true, null),
        CanonicalPhrase("Parma Manastırı", true, null),
        CanonicalPhrase("Madame Bovary", true, null),
        CanonicalPhrase("Aşk ve Gurur", true, "work"),
        CanonicalPhrase("Jane Eyre", true, null),
        CanonicalPhrase("Oliver Twist", true, null),
        CanonicalPhrase("David Copperfield", true, null),
        CanonicalPhrase("Moby Dick", true, null),
        CanonicalPhrase("Yaşlı Adam ve Deniz", true, "work"),
        CanonicalPhrase("Çanlar Kimin İçin Çalıyor", true, "work"),
        CanonicalPhrase("Muhteşem Gatsby", true, null),
        CanonicalPhrase("Çavdar Tarlasında Çocuklar", true, "work"),
        CanonicalPhrase("Vahşetin Çağrısı", true, "work"),
        CanonicalPhrase("Kırmızı Pazartesi", true, "work"),
        CanonicalPhrase("Bilinmeyen Bir Kadının Mektubu", true, "work"),
        CanonicalPhrase("Gılgamış Destanı", true, null),
        CanonicalPhrase("Gazap Üzümleri", true, "work"),
        CanonicalPhrase("Fareler ve İnsanlar", true, "work"),
        CanonicalPhrase("Şeker Portakalı", true, "work"),
        CanonicalPhrase("Gurur ve Önyargı", true, "work"),
        CanonicalPhrase("Uğultulu Tepeler", true, "work"),
        CanonicalPhrase("Monte Kristo Kontu", true, null),
        CanonicalPhrase("Vadideki Zambak", true, "work"),
        CanonicalPhrase("Kırmızı ve Siyah", true, "work"),
        CanonicalPhrase("İki Şehrin Hikâyesi", true, "work"),
        CanonicalPhrase("Beyaz Diş", true, "work"),
        CanonicalPhrase("Anna Karenina", true, null),
        CanonicalPhrase("Babalar ve Oğullar", true, "work"),
        CanonicalPhrase("Ölü Canlar", true, "work"),
        CanonicalPhrase("Büyük Umutlar", true, "work"),
        CanonicalPhrase("Cesur Yeni Dünya", true, "work"),
        CanonicalPhrase("Yüzyıllık Yalnızlık", true, "work"),
        // Iconic multi-word institutions (NO apostrophe!)
        CanonicalPhrase("Türk Dil Kurumu", false, null),
        CanonicalPhrase("Türk Tarih Kurumu", false, null),
        CanonicalPhrase("Türkiye Büyük Millet Meclisi", false, null),
        CanonicalPhrase("Türkiye Cumhuriyet Merkez Bankası", false, null),
        CanonicalPhrase("Türkiye Petrolleri Anonim Ortaklığı", false, null),
        CanonicalPhrase("Türkiye İstatistik Kurumu", false, null),
        CanonicalPhrase("Türkiye Bilimsel ve Teknolojik Araştırma Kurumu", false, null),
        CanonicalPhrase("Türkiye Radyo Televizyon Kurumu", false, null),
        CanonicalPhrase("Türk Standardları Enstitüsü", false, null),
        CanonicalPhrase("Türk Hava Yolları", false, null),
        CanonicalPhrase("Türk Silahlı Kuvvetleri", false, null),
        CanonicalPhrase("Genelkurmay Başkanlığı", false, null),
        CanonicalPhrase("Türk Kızılayı", false, null),
        CanonicalPhrase("Yeşilay Cemiyeti", false, null),
        CanonicalPhrase("Anadolu Ajansı", false, null),
        CanonicalPhrase("Ziraat Bankası", false, null),
        CanonicalPhrase("Halk Bankası", false, null),
        CanonicalPhrase("Vakıf Bank", false, null),
        CanonicalPhrase("Türkiye İş Bankası", false, null),
        CanonicalPhrase("İş Bankası", false, null),
        CanonicalPhrase("Garanti Bankası", false, null),
        CanonicalPhrase("Yapı Kredi Bankası", false, null),
        CanonicalPhrase("Bakanlar Kurulu", false, null),
        CanonicalPhrase("Yüksek Seçim Kurulu", false, null),
        CanonicalPhrase("Millî Güvenlik Kurulu", false, null),
        CanonicalPhrase("Hakimler ve Savcılar Kurulu", false, null),
        CanonicalPhrase("Anayasa Mahkemesi", false, null),
        CanonicalPhrase("Atatürk Orman Çiftliği", false, null),
        CanonicalPhrase("Atatürk Kültür Merkezi", false, null),
        CanonicalPhrase("Devlet Tiyatroları", false, null),
        CanonicalPhrase("Devlet Opera ve Balesi", false, null),
        CanonicalPhrase("Devlet Malzeme Ofisi", false, null),
        CanonicalPhrase("Devlet Hava Meydanları İşletmesi", false, null),
        CanonicalPhrase("Kredi ve Yurtlar Kurumu", false, null),
        CanonicalPhrase("Türkiye İş Kurumu", false, null),
        CanonicalPhrase("Toplu Konut İdaresi", false, null),
        CanonicalPhrase("Gelir İdaresi Başkanlığı", false, null),
        CanonicalPhrase("Tapu ve Kadastro Genel Müdürlüğü", false, null),
        CanonicalPhrase("Vakıflar Genel Müdürlüğü", false, null),
        CanonicalPhrase("Türkiye Futbol Federasyonu", false, null),
        CanonicalPhrase("Türkiye Basketbol Federasyonu", false, null),
        CanonicalPhrase("Türkiye Voleybol Federasyonu", false, null),
        CanonicalPhrase("Türk Tabipleri Birliği", false, null),
        CanonicalPhrase("Türkiye Barolar Birliği", false, null),
        CanonicalPhrase("İstanbul Ticaret Odası", false, null),
        CanonicalPhrase("Ankara Ticaret Odası", false, null),
        CanonicalPhrase("İstanbul Sanayi Odası", false, null),
        CanonicalPhrase("Kişisel Verileri Koruma Kurumu", false, null),
        CanonicalPhrase("Bilgi Teknolojileri ve İletişim Kurumu", false, null),
        CanonicalPhrase("Enerji Piyasası Düzenleme Kurumu", false, null),
        CanonicalPhrase("Cumhuriyet Halk Partisi", false, null),
        CanonicalPhrase("Adalet ve Kalkınma Partisi", false, null),
        CanonicalPhrase("Milliyetçi Hareket Partisi", false, null),
        CanonicalPhrase("Millî Kütüphane", false, null),
        CanonicalPhrase("Beyazıt Devlet Kütüphanesi", false, null),
        CanonicalPhrase("Anadolu Medeniyetleri Müzesi", false, null),
        CanonicalPhrase("İstanbul Arkeoloji Müzeleri", false, null),
        CanonicalPhrase("Topkapı Sarayı Müzesi", false, null),
        CanonicalPhrase("Pera Müzesi", false, null),
        CanonicalPhrase("Rahmi Koç Müzesi", false, null),
        CanonicalPhrase("Mevlana Müzesi", false, null),
        CanonicalPhrase("Zeugma Mozaik Müzesi", false, null),
        CanonicalPhrase("Mavi Köşe Bakkaliyesi", false, null),
        CanonicalPhrase("Karadeniz Teknik Üniversitesi", false, null),
        CanonicalPhrase("Çukurova Üniversitesi", false, null),
        CanonicalPhrase("Akdeniz Üniversitesi", false, null),
        CanonicalPhrase("Anadolu Üniversitesi", false, null),
        CanonicalPhrase("Atatürk Üniversitesi", false, null),
        CanonicalPhrase("Selçuk Üniversitesi", false, null),
        CanonicalPhrase("Erciyes Üniversitesi", false, null),
        CanonicalPhrase("Ondokuz Mayıs Üniversitesi", false, null),
        CanonicalPhrase("Çanakkale Onsekiz Mart Üniversitesi", false, null),
        CanonicalPhrase("Süleyman Demirel Üniversitesi", false, null),
        CanonicalPhrase("Mersin Üniversitesi", false, null),
        CanonicalPhrase("Kocaeli Üniversitesi", false, null),
        CanonicalPhrase("Sakarya Üniversitesi", false, null),
        CanonicalPhrase("Trakya Üniversitesi", false, null),
        CanonicalPhrase("Pamukkale Üniversitesi", false, null),
        CanonicalPhrase("Fırat Üniversitesi", false, null),
        CanonicalPhrase("İnönü Üniversitesi", false, null),
        CanonicalPhrase("Dicle Üniversitesi", false, null),
        CanonicalPhrase("Gaziantep Üniversitesi", false, null),
        CanonicalPhrase("Bilkent Üniversitesi", false, null),
        CanonicalPhrase("Koç Üniversitesi", false, null),
        CanonicalPhrase("Sabancı Üniversitesi", false, null),
        CanonicalPhrase("Özyeğin Üniversitesi", false, null),
        CanonicalPhrase("Bahçeşehir Üniversitesi", false, null),
        CanonicalPhrase("Bilgi Üniversitesi", false, null),
        CanonicalPhrase("Yeditepe Üniversitesi", false, null),
        CanonicalPhrase("Başkent Üniversitesi", false, null),
        CanonicalPhrase("Galatasaray Üniversitesi", false, null),
        CanonicalPhrase("Kadir Has Üniversitesi", false, null),
        CanonicalPhrase("Mimar Sinan Güzel Sanatlar Üniversitesi", false, null),
        CanonicalPhrase("Gebze Teknik Üniversitesi", false, null),
        CanonicalPhrase("İzmir Yüksek Teknoloji Enstitüsü", false, null),
        CanonicalPhrase("İzmir Ekonomi Üniversitesi", false, null),
        CanonicalPhrase("Robert Kolej", false, null),
        CanonicalPhrase("Ankara Fen Lisesi", false, null),
        CanonicalPhrase("İzmir Fen Lisesi", false, null),
        CanonicalPhrase("İstanbul Atatürk Fen Lisesi", false, null),
        CanonicalPhrase("Kadıköy Anadolu Lisesi", false, null),
        CanonicalPhrase("Bornova Anadolu Lisesi", false, null),
        CanonicalPhrase("Cağaloğlu Anadolu Lisesi", false, null),
        CanonicalPhrase("Vefa Lisesi", false, null),
        CanonicalPhrase("Pertevniyal Lisesi", false, null),
        CanonicalPhrase("Haydarpaşa Lisesi", false, null),
        CanonicalPhrase("Darüşşafaka Lisesi", false, null),
        CanonicalPhrase("Darüşşafaka Cemiyeti", false, null),
        CanonicalPhrase("Dünya Sağlık Örgütü", false, null),
        CanonicalPhrase("Dünya Bankası", false, null),
        CanonicalPhrase("Dünya Ticaret Örgütü", false, null),
        CanonicalPhrase("Uluslararası Para Fonu", false, null),
        CanonicalPhrase("Uluslararası Af Örgütü", false, null),
        CanonicalPhrase("Avrupa Konseyi", false, null),
        CanonicalPhrase("Avrupa Parlamentosu", false, null),
        CanonicalPhrase("Avrupa İnsan Hakları Mahkemesi", false, null),
        CanonicalPhrase("Birleşmiş Milletler Güvenlik Konseyi", false, null),
        CanonicalPhrase("Sosyal Güvenlik Kurumu", false, null),
        CanonicalPhrase("Yükseköğretim Kurulu", false, null),
        CanonicalPhrase("Radyo ve Televizyon Üst Kurulu", false, null),
        CanonicalPhrase("Bankacılık Düzenleme ve Denetleme Kurumu", false, null),
        CanonicalPhrase("Sermaye Piyasası Kurulu", false, null),
        CanonicalPhrase("Rekabet Kurumu", false, null),
        CanonicalPhrase("Devlet Su İşleri", false, null),
        CanonicalPhrase("Meteoroloji Genel Müdürlüğü", false, null),
        CanonicalPhrase("Emniyet Genel Müdürlüğü", false, null),
        CanonicalPhrase("Orman Genel Müdürlüğü", false, null),
        CanonicalPhrase("Karayolları Genel Müdürlüğü", false, null),
        CanonicalPhrase("Devlet Demir Yolları", false, null),
        CanonicalPhrase("Diyanet İşleri Başkanlığı", false, null),
        CanonicalPhrase("Millî Eğitim Bakanlığı", false, null),
        CanonicalPhrase("İçişleri Bakanlığı", false, null),
        CanonicalPhrase("Dışişleri Bakanlığı", false, null),
        CanonicalPhrase("Sağlık Bakanlığı", false, null),
        CanonicalPhrase("Adalet Bakanlığı", false, null),
        CanonicalPhrase("Hazine ve Maliye Bakanlığı", false, null),
        CanonicalPhrase("Maliye Bakanlığı", false, null),
        CanonicalPhrase("Millî Savunma Bakanlığı", false, null),
        CanonicalPhrase("Kültür ve Turizm Bakanlığı", false, null),
        CanonicalPhrase("Ulaştırma ve Altyapı Bakanlığı", false, null),
        CanonicalPhrase("Çevre, Şehircilik ve İklim Değişikliği Bakanlığı", false, null),
        CanonicalPhrase("Tarım ve Orman Bakanlığı", false, null),
        CanonicalPhrase("Sanayi ve Teknoloji Bakanlığı", false, null),
        CanonicalPhrase("Ticaret Bakanlığı", false, null),
        CanonicalPhrase("Enerji ve Tabii Kaynaklar Bakanlığı", false, null),
        CanonicalPhrase("Gençlik ve Spor Bakanlığı", false, null),
        CanonicalPhrase("Çalışma ve Sosyal Güvenlik Bakanlığı", false, null),
        CanonicalPhrase("Aile ve Sosyal Hizmetler Bakanlığı", false, null),
        CanonicalPhrase("Orta Doğu Teknik Üniversitesi", false, null),
        CanonicalPhrase("İstanbul Teknik Üniversitesi", false, null),
        CanonicalPhrase("Yıldız Teknik Üniversitesi", false, null),
        CanonicalPhrase("Dokuz Eylül Üniversitesi", false, null),
        CanonicalPhrase("Boğaziçi Üniversitesi", false, null),
        CanonicalPhrase("Ankara Üniversitesi", false, null),
        CanonicalPhrase("İstanbul Üniversitesi", false, null),
        CanonicalPhrase("Marmara Üniversitesi", false, null),
        CanonicalPhrase("Ege Üniversitesi", false, null),
        CanonicalPhrase("Hacettepe Üniversitesi", false, null),
        CanonicalPhrase("Gazi Üniversitesi", false, null),
        CanonicalPhrase("Bursa Uludağ Üniversitesi", false, null),
        CanonicalPhrase("Eskişehir Osmangazi Üniversitesi", false, null),
        CanonicalPhrase("Galatasaray Lisesi", false, null),
        CanonicalPhrase("Kabataş Erkek Lisesi", false, null),
        CanonicalPhrase("İstanbul Erkek Lisesi", false, null),
        CanonicalPhrase("Türk Dili ve Edebiyatı Bölümü", false, null),
        CanonicalPhrase("Siyasal Bilgiler Fakültesi", false, null),
        CanonicalPhrase("Başakşehir Çam ve Sakura Şehir Hastanesi", false, null),
        CanonicalPhrase("İstanbul Büyükşehir Belediyesi", false, null),
        CanonicalPhrase("Ankara Büyükşehir Belediyesi", false, null),
        CanonicalPhrase("İzmir Büyükşehir Belediyesi", false, null),
        CanonicalPhrase("Birleşmiş Milletler", false, null),
    )
}
