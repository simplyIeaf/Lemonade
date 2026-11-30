local SENT, ERRS, CALLS, yield, error_, iskud = ...
local rawequal_, select_, type_, tostring_, sub_ = rawequal, select, type, tostring, string.sub
local rpcall, rxpcall = pcall, xpcall

local check, after, cont

local function wrap(f)
	return function(...)
		return check(f(...))
	end
end

function after(t, ...)
	if t == nil then
		return ...
	end
	return cont(t, ...)
end

function check(...)
	local s = ...
	if rawequal_(s, SENT) then
		return after((select_(2, ...)), yield())
	end
	if rawequal_(s, CALLS) then
		local _, t, f = ...
		return after(t, f(select_(4, ...)))
	end
	if rawequal_(s, ERRS) then
		error_((select_(2, ...)), 2)
	end
	return ...
end

local function fix(ok, ...)
	if ok then
		return ok, ...
	end
	local e = ...
	if type_(e) == "userdata" and not iskud(e) then
		local s = tostring_(e)
		if sub_(s, 1, 15) == "runtime error: " then
			s = sub_(s, 16)
		end
		return false, s
	end
	return false, ...
end

pcall = function(f, ...)
	return fix(rpcall(f, ...))
end

xpcall = function(f, h, ...)
	return fix(rxpcall(f, h, ...))
end

return wrap, function(c)
	cont = c
end
