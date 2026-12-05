package com.vidya.web.app.school.form;

import com.vidya.master.school.dto.SchoolBoardAffiliationRequest;
import com.vidya.master.school.dto.SchoolBoardAffiliationResponse;
import com.vidya.master.school.entity.BoardAffiliationLevel;
import com.vidya.master.school.entity.BoardAffiliationStatus;
import com.vidya.master.school.entity.BoardAffiliationType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

/** Add / edit form for a board affiliation (same rules as {@link SchoolBoardAffiliationRequest}). */
@Getter
@Setter
public class BoardForm {

    @NotNull(message = "Board type is required")
    private BoardAffiliationType boardType;

    @Size(max = 150, message = "Board name must not exceed 150 characters")
    private String boardName;

    @NotBlank(message = "Affiliation number is required")
    @Size(max = 100, message = "Affiliation number must not exceed 100 characters")
    private String affiliationNumber;

    private BoardAffiliationLevel affiliationLevel;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate validFrom;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate validTo;

    private boolean primaryBoard;

    @Size(max = 500, message = "Affiliation letter URL must not exceed 500 characters")
    @Pattern(regexp = "^$|^(?i)https?://[^\\s<>\"]+$", message = "Affiliation letter URL must be an http:// or https:// link")
    private String affiliationLetterUrl;

    private BoardAffiliationStatus status;

    @AssertTrue(message = "Valid to must be on or after valid from")
    public boolean isDateRangeValid() {
        return validFrom == null || validTo == null || !validTo.isBefore(validFrom);
    }

    public static BoardForm from(SchoolBoardAffiliationResponse b) {
        BoardForm f = new BoardForm();
        f.boardType = b.boardType();
        f.boardName = b.boardName();
        f.affiliationNumber = b.affiliationNumber();
        f.affiliationLevel = b.affiliationLevel();
        f.validFrom = b.validFrom();
        f.validTo = b.validTo();
        f.primaryBoard = b.isPrimaryBoard();
        f.affiliationLetterUrl = b.affiliationLetterUrl();
        f.status = b.status();
        return f;
    }

    public SchoolBoardAffiliationRequest toRequest() {
        return new SchoolBoardAffiliationRequest(boardType, boardName, affiliationNumber, affiliationLevel, validFrom,
                validTo, primaryBoard, affiliationLetterUrl, status);
    }
}
