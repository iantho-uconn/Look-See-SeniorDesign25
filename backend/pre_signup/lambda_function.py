import logging

log = logging.getLogger(__name__)
log.setLevel(logging.INFO)

DISPOSABLE_DOMAINS = {
    "10minutemail.com", "10minutemail.net", "10minmail.com", "20minutemail.com",
    "33mail.com", "airmail.cc", "anonbox.net", "binkmail.com", "bobmail.info",
    "burnermail.io", "byom.de", "cock.li", "crazymailing.com", "deadaddress.com",
    "discard.email", "discardmail.com", "disposableemailaddresses.com",
    "disposableinbox.com", "dispostable.com", "dodgeit.com", "drdrb.net",
    "dropmail.me", "e4ward.com", "emaildienst.de", "emailfake.com",
    "emailondeck.com", "emailsensei.com", "emailtemporanea.com",
    "emailtemporario.com.br", "emailthe.net", "emailtmp.com", "fakeinbox.com",
    "fakemail.net", "fakemailgenerator.com", "filzmail.com", "fmail.co.uk",
    "getairmail.com", "getnada.com", "getonemail.com", "grr.la",
    "guerrillamail.biz", "guerrillamail.com", "guerrillamail.de",
    "guerrillamail.info", "guerrillamail.net", "guerrillamail.org",
    "guerrillamailblock.com", "harakirimail.com", "hidemail.de",
    "hushmail.me", "incognitomail.com", "incognitomail.net", "incognitomail.org",
    "inboxalias.com", "inboxbear.com", "instant-mail.de", "jetable.org",
    "kasmail.com", "koszmail.pl", "kurzepost.de", "lroid.com", "mail-temporaire.fr",
    "mail.tm", "mail.gw", "mailcatch.com", "maildrop.cc", "maileater.com",
    "mailexpire.com", "mailforspam.com", "mailfreeonline.com", "mailhazard.com",
    "mailimate.com", "mailin8r.com", "mailinator.com", "mailinator.net",
    "mailinator.org", "mailinator2.com", "mailismagic.com", "mailme.lv",
    "mailmetrash.com", "mailmoat.com", "mailnator.com", "mailnesia.com",
    "mailnull.com", "mailsac.com", "mailscrap.com", "mailseal.de",
    "mailshell.com", "mailsiphon.com", "mailtemp.info", "mailtothis.com",
    "mailzilla.com", "mintemail.com", "mjukglass.nu", "moakt.com", "moakt.ws",
    "mohmal.com", "my10minutemail.com", "mytemp.email", "mytrashmail.com",
    "nada.email", "nada.ltd", "neomailbox.com", "nervmich.net", "netmails.net",
    "neverbox.com", "no-spam.ws", "nobulk.com", "noclickemail.com", "nogmailspam.info",
    "nomail.xl.cx", "nomail2me.com", "nospam.ze.tc", "nospam4.us", "nospamfor.us",
    "nowmymail.com", "objectmail.com", "obobbo.com", "oneoffemail.com",
    "onewaymail.com", "opayq.com", "ordinaryamerican.net", "owlpic.com",
    "pookmail.com", "proxymail.eu", "putthisinyourspamdatabase.com",
    "quickinbox.com", "rcpt.at", "recode.me", "recursor.net", "rhyta.com",
    "rtrtr.com", "s0ny.net", "safe-mail.net", "safetymail.info", "sandelf.de",
    "saynotospams.com", "selfdestructingmail.com", "sharklasers.com",
    "shieldedmail.com", "shiftmail.com", "shitmail.me", "shortmail.net",
    "sibmail.com", "skeefmail.com", "slaskpost.se", "slopsbox.com",
    "smellfear.com", "snakemail.com", "sneakemail.com", "snkmail.com",
    "sofort-mail.de", "sogetthis.com", "soodonims.com", "spam.la", "spam4.me",
    "spamavert.com", "spambob.com", "spambob.net", "spambog.com", "spambog.de",
    "spambog.ru", "spambox.info", "spambox.us", "spamcannon.com", "spamcero.com",
    "spamcorptastic.com", "spamcowboy.com", "spamday.com", "spamex.com",
    "spamfree24.com", "spamfree24.de", "spamfree24.eu", "spamfree24.info",
    "spamfree24.net", "spamfree24.org", "spamgourmet.com", "spamherelots.com",
    "spamhereplease.com", "spamhole.com", "spaml.com", "spammotel.com",
    "spamobox.com", "spamspot.com", "spamthis.co.uk", "spamtroll.net",
    "speed.1s.fr", "superrito.com", "suremail.info", "teleworm.us",
    "temp-mail.io", "temp-mail.org", "temp-mail.ru", "tempail.com",
    "tempalias.com", "tempe-mail.com", "tempemail.biz", "tempemail.co.za",
    "tempemail.com", "tempemail.net", "tempinbox.co.uk", "tempinbox.com",
    "tempmail.co", "tempmail.com", "tempmail.de", "tempmail.eu", "tempmail.it",
    "tempmail.net", "tempmail.plus", "tempmail.us", "tempmailaddress.com",
    "tempmailo.com", "tempomail.fr", "temporaryemail.net", "temporaryemail.us",
    "temporaryforwarding.com", "temporaryinbox.com", "temporarymailaddress.com",
    "tempymail.com", "thankyou2010.com", "thisisnotmyrealemail.com",
    "throwam.com", "throwawayemailaddress.com", "throwawaymail.com",
    "tilien.com", "tmail.ws", "tmailinator.com", "tradermail.info",
    "trash-amil.com", "trash-mail.at", "trash-mail.com", "trash-mail.de",
    "trash2009.com", "trashdevil.com", "trashdevil.de", "trashemail.de",
    "trashmail.at", "trashmail.com", "trashmail.de", "trashmail.me",
    "trashmail.net", "trashmail.org", "trashmail.ws", "trashmailer.com",
    "trashymail.com", "trashymail.net", "trbvm.com", "turual.com",
    "twinmail.de", "tyldd.com", "uggsrock.com", "upliftnow.com", "uplipht.com",
    "venompen.com", "veryrealemail.com", "viditag.com", "viewcastmedia.com",
    "webm4il.info", "wegwerfadresse.de", "wegwerfemail.com", "wegwerfemail.de",
    "wegwerfmail.de", "wegwerfmail.net", "wegwerfmail.org", "wetrainbayarea.com",
    "wh4f.org", "whyspam.me", "willhackforfood.biz", "willselfdestruct.com",
    "winemaven.info", "wronghead.com", "wuzup.net", "wuzupmail.net",
    "wwwnew.eu", "xagloo.com", "xemaps.com", "xents.com", "xmaily.com",
    "xoxy.net", "yep.it", "yogamaven.com", "yopmail.com", "yopmail.fr",
    "yopmail.net", "yourdomain.com", "ypmail.webarnak.fr.eu.org", "yuurok.com",
    "zehnminuten.de", "zehnminutenmail.de", "zippymail.info", "zoaxe.com", "zoemail.org",
}


def _is_disposable(domain):
    parts = domain.split(".")
    for i in range(len(parts) - 1):
        candidate = ".".join(parts[i:])
        if candidate in DISPOSABLE_DOMAINS:
            return True
    return False


def lambda_handler(event, context):
    if event.get("triggerSource") != "PreSignUp_SignUp":
        return event

    attrs = (event.get("request") or {}).get("userAttributes") or {}
    email = str(attrs.get("email") or "").strip().lower()
    if "@" not in email or email.startswith("@") or email.endswith("@"):
        raise ValueError("Please enter a valid email address.")

    local, domain = email.rsplit("@", 1)
    if not local or "." not in domain:
        raise ValueError("Please enter a valid email address.")

    if _is_disposable(domain):
        log.info("Blocked disposable signup domain=%s", domain)
        raise ValueError("Disposable or temporary email addresses are not allowed. Please use a permanent email address.")

    return event
