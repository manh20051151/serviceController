package iuh.fit.backend.service;

import iuh.fit.backend.dto.request.SchoolDTO;
import iuh.fit.backend.entity.School;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.repository.SchoolRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class SchoolService {
    private final SchoolRepository schoolRepository;

    @Transactional
    public School createSchool(SchoolDTO schoolDTO) {
        // Kiểm tra tên trường đã tồn tại chưa
        if (schoolRepository.existsByName(schoolDTO.getName())) {
            throw new AppException(ErrorCode.SCHOOL_EXISTED);
        }

        School school = School.builder()
                .name(schoolDTO.getName())
                .description(schoolDTO.getDescription())
                .img(schoolDTO.getImg())
                .build();

        return schoolRepository.save(school);
    }

    @Transactional(readOnly = true)
    public List<School> getAllSchools() {
        return schoolRepository.findAll();
    }

    @Transactional(readOnly = true)
    public School getSchoolById(Long id) {
        return schoolRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.SCHOOL_NOT_FOUND));
    }

    @Transactional
    public School updateSchool(Long id, SchoolDTO schoolDTO) {
        School school = getSchoolById(id);

        // Kiểm tra nếu tên mới đã tồn tại (và không phải là tên hiện tại)
        if (!school.getName().equals(schoolDTO.getName()) && 
            schoolRepository.existsByName(schoolDTO.getName())) {
            throw new AppException(ErrorCode.SCHOOL_EXISTED);
        }

        school.setName(schoolDTO.getName());
        school.setDescription(schoolDTO.getDescription());
        school.setImg(schoolDTO.getImg());

        return schoolRepository.save(school);
    }

    @Transactional
    public void deleteSchool(Long id) {
        School school = getSchoolById(id);
        schoolRepository.delete(school);
    }
} 