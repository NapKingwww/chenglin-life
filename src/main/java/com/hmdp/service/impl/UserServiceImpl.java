package com.hmdp.service.impl;

import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.LoginFormDTO;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.User;
import com.hmdp.mapper.UserMapper;
import com.hmdp.service.IUserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.servlet.http.HttpSession;

@Slf4j
@Service
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements IUserService {

    private static final String LOGIN_CODE_SESSION_KEY = "login:code";
    private static final String LOGIN_USER_SESSION_KEY = "login:user";

    @Override
    public Result sendCode(String phone, HttpSession session) {
        // 生成 6 位随机验证码
        String code = RandomUtil.randomNumbers(6);
        // 存 Session（Day01 方案，简单直接，Postman 自动带 Cookie）
        session.setAttribute(LOGIN_CODE_SESSION_KEY, code);
        // 后端日志打印验证码（代替真的发短信，测试用）
        log.info("【验证码发送】手机号: {}, 验证码: {}", phone, code);
        return Result.ok();
    }

    @Override
    public Result login(LoginFormDTO loginForm, HttpSession session) {
        String phone = loginForm.getPhone();
        String code = loginForm.getCode();
        String password = loginForm.getPassword();

        // 方式1：手机验证码登录
        if (code != null && !code.isEmpty()) {
            // 从 Session 拿之前存的验证码
            Object savedCode = session.getAttribute(LOGIN_CODE_SESSION_KEY);
            if (savedCode == null) {
                return Result.fail("请先获取验证码");
            }
            if (!savedCode.toString().equals(code)) {
                return Result.fail("验证码错误");
            }
            // 验证码校验通过，查用户（没有就自动注册）
            User user = lambdaQuery().eq(User::getPhone, phone).one();
            if (user == null) {
                // 自动注册
                user = new User();
                user.setPhone(phone);
                user.setNickName("user_" + phone);
                save(user);
            }
            // 登录成功，把 UserDTO 存 Session
            UserDTO userDTO = new UserDTO();
            userDTO.setId(user.getId());
            userDTO.setNickName(user.getNickName());
            userDTO.setIcon(user.getIcon());
            session.setAttribute(LOGIN_USER_SESSION_KEY, userDTO);
            // 用完清掉验证码
            session.removeAttribute(LOGIN_CODE_SESSION_KEY);
            return Result.ok();
        }

        // 方式2：密码登录
        if (password != null && !password.isEmpty()) {
            User user = lambdaQuery().eq(User::getPhone, phone).one();
            if (user == null) {
                return Result.fail("用户不存在");
            }
            if (!password.equals(user.getPassword())) {
                return Result.fail("密码错误");
            }
            UserDTO userDTO = new UserDTO();
            userDTO.setId(user.getId());
            userDTO.setNickName(user.getNickName());
            userDTO.setIcon(user.getIcon());
            session.setAttribute(LOGIN_USER_SESSION_KEY, userDTO);
            return Result.ok();
        }

        return Result.fail("请输入验证码或密码");
    }

    @Override
    public Result logout() {
        return Result.ok();
    }
}