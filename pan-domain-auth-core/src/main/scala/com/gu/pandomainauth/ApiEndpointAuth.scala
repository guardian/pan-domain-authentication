package com.gu.pandomainauth

import cats.Monad
import com.gu.pandomainauth.internal.planning.{ApiEndpoint, AuthPlanner, AuthStatusFromRequest, PageEndpoint, WithholdAccess}
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter.RequestAdapter

class ApiEndpointAuth[Req: RequestAdapter, Resp, F[_] : Monad](
  authPlanner: AuthPlanner[ApiEndpoint.RespType, ApiEndpoint.RespMod],
  responseModifier: WebFrameworkAdapter.ResponseModifier[Resp],
  responseAdapter: WebFrameworkAdapter.ApiResponseAdapter[Resp],
  cookieResponses: CookieResponses
) extends AbstractEndpointAuth[Req, ApiEndpoint.RespType, ApiEndpoint.RespMod, Resp, F](
  cookieResponses.apiEndpoint,
  responseModifier,
  authPlanner
) with EndpointAuth[Req, Resp, F] {

  override def handleWithholdAccess(pandaResp: ApiEndpoint.RespType with WithholdAccess): Resp = pandaResp match {
    case disallow: ApiEndpoint.DisallowApiAccess => responseAdapter.handleDisallow(disallow.statusCode)
  }
}

object ApiEndpointAuth {
  def apply[Req: RequestAdapter, Resp, F[_] : Monad](
    responseModifier: WebFrameworkAdapter.ResponseModifier[Resp],
    responseAdapter: WebFrameworkAdapter.ApiResponseAdapter[Resp],
    cookieResponses: CookieResponses
  )(
    implicit authStatusFromRequest: AuthStatusFromRequest
  ) = new ApiEndpointAuth[Req, Resp, F](new AuthPlanner[ApiEndpoint.RespType, ApiEndpoint.RespMod](ApiEndpointAuthStatusHandler), responseModifier, responseAdapter, cookieResponses)
}
