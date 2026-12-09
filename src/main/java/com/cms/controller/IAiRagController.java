package com.cms.controller;

import com.cms.dto.DtoAiRagAskRequest;
import com.cms.dto.DtoAiRagAskResponse;
import com.cms.dto.DtoAiRagStatus;
import com.cms.entity.RootEntityResponse;

public interface IAiRagController {

  RootEntityResponse<DtoAiRagAskResponse> ask(DtoAiRagAskRequest request);

  RootEntityResponse<DtoAiRagStatus> reindex(boolean force);

  RootEntityResponse<DtoAiRagStatus> getStatus();
}
