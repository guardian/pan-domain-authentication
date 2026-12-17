package com.gu.pandomainauth.service

import cats.Id
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport
import com.google.api.client.googleapis.json.GoogleJsonResponseException
import com.google.api.client.json.gson.GsonFactory
import com.google.api.client.util.SecurityUtils
import com.google.api.services.directory.model.Groups
import com.google.api.services.directory.{Directory, DirectoryScopes}
import com.google.auth.http.HttpCredentialsAdapter
import com.google.auth.oauth2.ServiceAccountCredentials
import com.gu.pandomainauth.{PanDomainAuthSettingsRefresher, S3BucketLoader}
import com.gu.pandomainauth.model.{AuthenticatedUser, Google2FAGroupSettings}
import org.slf4j.LoggerFactory

import scala.concurrent.{Future, blocking}
import scala.jdk.CollectionConverters.*

class GroupChecker(config: Google2FAGroupSettings, s3BucketLoader: S3BucketLoader, appName: String) {
  private val logger = LoggerFactory.getLogger(this.getClass)

  private val transport = GoogleNetHttpTransport.newTrustedTransport()
  private val jsonFactory = GsonFactory.getDefaultInstance()

  private val credentials = ServiceAccountCredentials.newBuilder()
    .setClientId("not-needed-but-must-not-be-null")
    .setClientEmail(config.serviceAccountId)
    .setScopes(List(DirectoryScopes.ADMIN_DIRECTORY_GROUP_READONLY).asJavaCollection)
    .setServiceAccountUser(config.adminUserEmail)
    .setPrivateKey(loadServiceAccountPrivateKey)
    .build

  private val httpCredentialsAdapter = new HttpCredentialsAdapter(credentials)

  protected val directory = new Directory.Builder(transport, jsonFactory, httpCredentialsAdapter)
    .setApplicationName(appName)
    .build

  private def loadServiceAccountPrivateKey = {
    val serviceAccountPrivateKey = SecurityUtils.loadPrivateKeyFromKeyStore(
      SecurityUtils.getPkcs12KeyStore,
      s3BucketLoader.inputStreamFetching(config.serviceAccountCert),
      "notasecret", "privatekey", "notasecret"
    )

    try { s3BucketLoader.inputStreamFetching(config.serviceAccountCert).close() } catch { case _ : Throwable => }

    serviceAccountPrivateKey
  }

  private def withGoogle4xxErrorHandling(f: => Boolean): Boolean = {
    try {
      f
    } catch {
      case e: GoogleJsonResponseException if e.getStatusCode >= 400 && e.getStatusCode < 500 =>
        logger.error("Received 4xx error response from Google API", e)
        false
    }
  }

  protected def hasGroup(query: Directory#Groups#List, groupId: String): Boolean =
    withGoogle4xxErrorHandling {
      val groupsResponse = query.execute()
      val hasGroupOnPage = Option(groupsResponse.getGroups).exists(_.asScala.exists(_.getEmail == groupId))
      hasGroupOnPage || (if(hasMoreGroups(groupsResponse)) hasGroup( query.setPageToken(groupsResponse.getNextPageToken), groupId ) else false)
    }

  protected def hasGroup(userEmail: String, groupId: String): Boolean =
    withGoogle4xxErrorHandling {
      directory.members().hasMember(groupId, userEmail).execute().getIsMember()
    }

  private def hasMoreGroups(groupsResponse: Groups): Boolean = {
    val token = groupsResponse.getNextPageToken
    token != null && token.nonEmpty
  }
}

class GoogleGroupChecker(config: Google2FAGroupSettings, s3BucketLoader: S3BucketLoader, appName: String) extends GroupChecker(config, s3BucketLoader, appName) {

  def checkGroups(authenticatedUser: AuthenticatedUser, groupIds: List[String]): Either[String, Boolean] = {
    val query = directory.groups().list().setUserKey(authenticatedUser.user.email)
    if (groupIds.isEmpty) Left("No groups specified.")
    else Right(groupIds.foldLeft(true){(acc, groupId) => acc & hasGroup(query, groupId)})
  }

}

class Google2FAGroupChecker(config: Google2FAGroupSettings, s3BucketLoader: S3BucketLoader, appName: String)
  extends GroupChecker(config, s3BucketLoader, appName) with TwoFactorAuthChecker[Id] {

  def checkMultifactor(authenticatedUser: AuthenticatedUser): Boolean =
    checkMultifactor(authenticatedUser.user.email)

  private def checkMultifactor(userEmail: String): Boolean =
    hasGroup(userEmail, config.multifactorGroupId)

  override def check(userEmail: String): Boolean = checkMultifactor(userEmail)
}

object Google2FAGroupChecker {
  /**
   * A 2FA checker for the Google 2FA group in the Panda settings, if they configure one. Creating the checker
   * loads a service-account key from S3, so it's deferred until the first 2FA check (ie the first login).
   */
  def deferredFor(settingsRefresher: PanDomainAuthSettingsRefresher, appName: String): Option[TwoFactorAuthChecker[Id]] =
    settingsRefresher.settings.google2FAGroupSettings.map { google2FAGroupSettings =>
      TwoFactorAuthChecker.deferredUntilFirstUse[Id](
        new Google2FAGroupChecker(google2FAGroupSettings, settingsRefresher.s3BucketLoader, appName)
      )
    }
}
