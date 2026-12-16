package com.gu.pandomainauth.oauth

import java.math.BigInteger
import java.security.SecureRandom

/**
 * The OAuth `state` parameter: sent to the OAuth provider, and returned unchanged on the OAuth callback.
 *
 * @param sessionId        identifies this login attempt, and namespaces the temporary cookies used for OAuth, so
 *                         that several tabs can log in concurrently without overwriting each other's cookies.
 * @param antiForgeryToken must match the value stored in this login attempt's anti-forgery cookie, proving that the
 *                         callback is in response to a login started by this browser.
 */
case class OAuthState(sessionId: String, antiForgeryToken: String) {
  val value: String = s"$sessionId+$antiForgeryToken"
}

object OAuthState {
  private val random = new SecureRandom()

  def generate(): OAuthState = OAuthState(
    sessionId = Integer.toString(random.nextInt(Integer.MAX_VALUE), 36),
    antiForgeryToken = new BigInteger(130, random).toString(32)
  )

  def parse(value: String): Option[OAuthState] = value.split('+') match {
    case Array(sessionId, antiForgeryToken) if sessionId.nonEmpty && antiForgeryToken.nonEmpty =>
      Some(OAuthState(sessionId, antiForgeryToken))
    case _ => None
  }
}
