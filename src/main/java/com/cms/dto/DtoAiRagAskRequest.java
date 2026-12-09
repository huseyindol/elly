package com.cms.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DtoAiRagAskRequest {

  @NotBlank(message = "Soru zorunludur")
  @Size(min = 3, max = 1000, message = "Soru 3 ile 1000 karakter arasında olmalıdır")
  private String question;
}
