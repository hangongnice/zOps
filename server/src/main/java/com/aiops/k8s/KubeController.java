package com.aiops.k8s;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/k8s/clusters")
public class KubeController {
    private final KubeClusters clusters;
    private final KubeResources resources;
    private final KubeScales scales;
    private final KubeEvidenceService evidence;
    private final UserRepositories.UserRepo users;
    public KubeController(KubeClusters clusters,KubeResources resources,KubeScales scales,KubeEvidenceService evidence,UserRepositories.UserRepo users){
        this.clusters=clusters;this.resources=resources;this.scales=scales;this.evidence=evidence;this.users=users;
    }
    private SysUser actor(HttpServletRequest req){
        var u=AuthInterceptor.currentUser(req,users);
        if(u==null)throw new BizException(401,"请先登录");
        return u;
    }
    @GetMapping
    public ApiResponse<?> list(HttpServletRequest req){return ApiResponse.ok(clusters.list(actor(req)));}
    @PostMapping
    public ApiResponse<?> add(@RequestBody KubeClusters.Connection input,HttpServletRequest req){return ApiResponse.ok(clusters.save(null,input,actor(req)));}
    @PutMapping("/{id}")
    public ApiResponse<?> update(@PathVariable long id,@RequestBody KubeClusters.Connection input,HttpServletRequest req){return ApiResponse.ok(clusters.save(id,input,actor(req)));}
    @PostMapping("/test")
    public ApiResponse<?> test(@RequestBody KubeClusters.Connection input,HttpServletRequest req){return ApiResponse.ok(clusters.probeInput(input,actor(req)));}
    @PostMapping("/{id}/test")
    public ApiResponse<?> testSaved(@PathVariable long id,HttpServletRequest req){return ApiResponse.ok(clusters.probeSaved(id,actor(req)));}
    @DeleteMapping("/{id}")
    public ApiResponse<?> detach(@PathVariable long id,HttpServletRequest req){clusters.detach(id,actor(req));return ApiResponse.ok(null);}
    @GetMapping("/{id}/permissions")
    public ApiResponse<?> permissions(@PathVariable long id,HttpServletRequest req){return ApiResponse.ok(clusters.permissions(id,actor(req)));}
    @PutMapping("/{id}/permissions")
    public ApiResponse<?> permissions(@PathVariable long id,@RequestBody List<KubeClusters.Permission> input,HttpServletRequest req){return ApiResponse.ok(clusters.setPermissions(id,input,actor(req)));}
    @GetMapping("/{id}/resources/{kind}")
    public ApiResponse<?> listResources(@PathVariable long id,@PathVariable String kind,@RequestParam(required=false) String namespace,HttpServletRequest req){
        return ApiResponse.ok(resources.list(id,kind,namespace,actor(req)));
    }
    @GetMapping("/{id}/logs")
    public ApiResponse<?> logs(@PathVariable long id,@RequestParam String namespace,@RequestParam String pod,@RequestParam String uid,
                               @RequestParam String container,@RequestParam(defaultValue="false") boolean previous,HttpServletRequest req){
        return ApiResponse.ok(resources.logs(id,namespace,pod,uid,container,previous,actor(req)));
    }
    @GetMapping("/{id}/scales")
    public ApiResponse<?> scales(@PathVariable long id,@RequestParam String namespace,HttpServletRequest req){return ApiResponse.ok(scales.list(id,namespace,actor(req)));}
    @PostMapping("/{id}/scales")
    public ApiResponse<?> submit(@PathVariable long id,@RequestBody KubeScales.Request input,HttpServletRequest req){return ApiResponse.ok(scales.submit(id,input,actor(req)));}
    @PostMapping("/{id}/scales/{sid}/approve")
    public ApiResponse<?> approve(@PathVariable long id,@PathVariable long sid,HttpServletRequest req){return ApiResponse.ok(scales.approve(id,sid,actor(req)));}
    @PostMapping("/{id}/scales/{sid}/cancel")
    public ApiResponse<?> cancel(@PathVariable long id,@PathVariable long sid,HttpServletRequest req){return ApiResponse.ok(scales.cancel(id,sid,actor(req)));}
    @PostMapping("/{id}/scales/{sid}/verify")
    public ApiResponse<?> verify(@PathVariable long id,@PathVariable long sid,HttpServletRequest req){return ApiResponse.ok(scales.verify(id,sid,actor(req)));}
    @GetMapping("/{id}/cases")
    public ApiResponse<?> cases(@PathVariable long id,@RequestParam String namespace,HttpServletRequest req){return ApiResponse.ok(evidence.list(id,namespace,actor(req)));}
    @PostMapping("/{id}/cases")
    public ApiResponse<?> openCase(@PathVariable long id,@RequestBody KubeEvidenceService.OpenCase input,HttpServletRequest req){return ApiResponse.ok(evidence.open(id,input,actor(req)));}
    @GetMapping("/{id}/cases/{caseId}")
    public ApiResponse<?> incident(@PathVariable long id,@PathVariable long caseId,HttpServletRequest req){return ApiResponse.ok(evidence.forDiagnosis(id,caseId,actor(req)));}
    @PostMapping("/{id}/cases/{caseId}/evidence")
    public ApiResponse<?> append(@PathVariable long id,@PathVariable long caseId,@RequestBody KubeEvidenceService.AddEvidence input,HttpServletRequest req){return ApiResponse.ok(evidence.append(id,caseId,input,actor(req)));}
    @DeleteMapping("/{id}/cases/{caseId}/evidence/{eid}")
    public ApiResponse<?> remove(@PathVariable long id,@PathVariable long caseId,@PathVariable long eid,HttpServletRequest req){return ApiResponse.ok(evidence.remove(id,caseId,eid,actor(req)));}
}
